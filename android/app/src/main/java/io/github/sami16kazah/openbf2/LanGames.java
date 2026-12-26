package io.github.sami16kazah.openbf2;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Finds the games other phones and PCs host on this network, as the game's own LAN page does: a question to
 * everybody on the query port, which every hosted game answers with its map and players.
 */
final class LanGames {
    static final int QUERY_PORT = 29900, GAME_PORT = 16567;
    private static final byte[] QUESTION = {(byte) 0xFE, (byte) 0xFD, 0, 'O', 'B', 'F', '2', (byte) 0xFF, 0, 0};

    static final class Game {
        String address, name, map, mod, mode;
        int port, players, max, size;
        /** Whether it asks for a password. */
        boolean password;
        /** Whether it is still loading its map: it answers, but has nothing to tell yet. */
        boolean loading() { return map.isEmpty(); }
    }

    /** The games of this mod on the network. It waits up to the given time: not for the UI thread. */
    static List<Game> search(String mod, int millis) throws Exception {
        Map<String, Game> found = new LinkedHashMap<>();
        Set<String> own = new LinkedHashSet<>();
        Set<InetAddress> targets = new LinkedHashSet<>();
        targets.add(InetAddress.getByName("255.255.255.255"));
        for (InterfaceAddress a : addresses()) {
            own.add(a.getAddress().getHostAddress());
            if (a.getBroadcast() != null) targets.add(a.getBroadcast());
        }
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(true);
            socket.setSoTimeout(150);
            long end = System.currentTimeMillis() + millis, ask = 0;
            byte[] buffer = new byte[4096];
            while (System.currentTimeMillis() < end) {
                if (System.currentTimeMillis() >= ask) {
                    for (InetAddress t : targets)
                        try {
                            socket.send(new DatagramPacket(QUESTION, QUESTION.length, t, QUERY_PORT));
                        } catch (Exception ignored) {
                            // a network that takes no broadcasts (mobile data)
                        }
                    ask = System.currentTimeMillis() + 700;
                }
                DatagramPacket answer = new DatagramPacket(buffer, buffer.length);
                try {
                    socket.receive(answer);
                } catch (SocketTimeoutException e) {
                    continue;
                }
                Game g = read(Arrays.copyOf(buffer, answer.getLength()));
                if (g == null || !(g.loading() || g.mod.equalsIgnoreCase(mod))) continue;
                g.address = answer.getAddress().getHostAddress();
                Game old = found.get(g.address);
                if (old == null || old.loading()) found.put(g.address, g);
            }
        }
        return new ArrayList<>(found.values());
    }

    /** One answer: 0, the question's four bytes, then names and values, each ended by a zero. */
    static Game read(byte[] data) {
        if (data.length < 6 || data[0] != 0 || !Arrays.equals(Arrays.copyOfRange(data, 1, 5), Arrays.copyOfRange(QUESTION, 3, 7)))
            return null;
        String[] parts = new String(data, 5, data.length - 5, StandardCharsets.ISO_8859_1).split("\0", -1);
        Map<String, String> values = new HashMap<>();
        for (int i = 0; i + 1 < parts.length && !parts[i].isEmpty(); i += 2) values.put(parts[i], parts[i + 1]);
        if (!values.containsKey("hostname")) return null;
        Game g = new Game();
        g.map = text(values, "mapname");
        g.mod = text(values, "gamevariant");
        g.name = text(values, "hostname").trim();
        g.mode = text(values, "gametype").trim();
        g.size = number(values, "bf2_mapsize", 0);
        g.password = text(values, "password").trim().equals("1");
        g.port = number(values, "hostport", GAME_PORT);
        g.players = number(values, "numplayers", 0);
        g.max = number(values, "maxplayers", 0);
        return g;
    }

    private static String text(Map<String, String> values, String key) {
        String s = values.get(key);
        return s == null ? "" : s;
    }

    private static int number(Map<String, String> values, String key, int fallback) {
        try {
            int n = Integer.parseInt(text(values, key).trim());
            return n > 0 && n < 65536 ? n : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static List<InterfaceAddress> addresses() {
        List<InterfaceAddress> out = new ArrayList<>();
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback()) continue;
                for (InterfaceAddress a : n.getInterfaceAddresses())
                    if (a.getAddress() instanceof Inet4Address) out.add(a);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** This phone's address on the Wi-Fi or its own hotspot, or null. */
    static String own() {
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                // wlan0, swlan0 and ap0 are the Wi-Fi and the hotspot; mobile networks give local addresses too
                if (!n.isUp() || !n.getName().matches("(wlan|swlan|ap|eth).*")) continue;
                for (InterfaceAddress a : n.getInterfaceAddresses())
                    if (a.getAddress() instanceof Inet4Address && local(a.getAddress().getHostAddress()))
                        return a.getAddress().getHostAddress();
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** An address of a local network (the engine joins no other in Project Reality). */
    static boolean local(String address) {
        if (!address.matches("\\d{1,3}(\\.\\d{1,3}){3}")) return false;
        String[] p = address.split("\\.");
        int a = Integer.parseInt(p[0]), b = Integer.parseInt(p[1]);
        for (String x : p) if (Integer.parseInt(x) > 255) return false;
        return a == 10 || (a == 172 && b >= 16 && b <= 31) || (a == 192 && b == 168) || (a == 169 && b == 254);
    }

    /** A map's folder name from the name a game reports. */
    static String folder(String map) { return map.trim().toLowerCase(Locale.ROOT).replace(' ', '_'); }

    private LanGames() {}
}
