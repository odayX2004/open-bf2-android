package io.github.sami16kazah.openbf2;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * The touch layout the player edits with MORE &gt; EDIT HUD, kept in files/touch-layout.txt, and the context
 * arithmetic that FpsPad and the editor share. Pure Java (only java.*), so the host JVM tests it.
 * <ul>
 * <li>Every context has a chain of levels (tiers) from general to specific: all, then the class, the role and
 *     the seat while playing; screen, then its group, on in-game screens; menu in the menus. A level stores
 *     only what it changes, and for each field (place, size, hidden) the most specific level that sets it
 *     wins.</li>
 * <li>A copy of a control (fire#1) or a MORE action added as a button (+map#1) is defined at a home tier and
 *     exists there and in every more specific tier.</li>
 * </ul>
 * The engine publishes no vehicle model, only the HUD type, the category and the seat, so vehicles of one
 * class share their levels.
 */
final class TouchLayout {
    static final String FILE = "touch-layout.txt", HEADER = "openbf2-touch-layout";
    static final int VERSION = 1;
    static final int MODE_MENU = 0, MODE_HUD = 1, MODE_PLAY = 2;
    /** Play situations, numbered as in the touch design (1 and 2 are the menu and HUD-screen modes). */
    static final int FOOT = 3, SKYDIVE = 4, CANOPY = 5, LADDER = 6, DEAD = 7, TANK = 8, CAR = 9,
            GUNNER = 10, PASSENGER = 11, JET = 12, HELI = 13, BOAT = 14;
    static final int K_W = 1, K_S = 4, K_SHIFT = 16;           // FpsPad's stick bits
    static final int CELL_SLOT = 30, CELL_SEAT = 40;            // FpsPad's CL_SLOT, CL_SEAT
    static final int MAX_DEFS = 32, MAX_COPIES = 8, SIZE_MIN = 50, SIZE_MAX = 200, MAX_BYTES = 65536;

    // contexts
    static final String PLAY = "play", SCREEN = "screen", MENU = "menu";
    static final String[] CLASSES = {"all", "foot", "skydive", "canopy", "ladder", "dead",
            "tank", "apc", "aa", "jeep", "boat", "jet", "heli", "gun", "other"};   // indices 0..14
    static final String[] INFANTRY_ROLES = {"", "soldier", "leader", "cmdr"};
    static final String[] SEAT_ROLES = {"", "driver", "gunner", "passenger"};
    static final String[] SCREENS = {"spawn", "cmdr", "other"};
    private static final int C_FOOT = 1, C_SKYDIVE = 2, C_CANOPY = 3, C_LADDER = 4, C_DEAD = 5, C_TANK = 6, C_APC = 7,
            C_AA = 8, C_JEEP = 9, C_BOAT = 10, C_JET = 11, C_HELI = 12, C_GUN = 13, C_OTHER = 14;
    private static final String[] CLASS_LABELS = {"ALL", "ON FOOT", "SKYDIVING", "PARACHUTE", "LADDER", "DEAD",
            "TANK", "APC", "ANTI-AIR", "JEEP / CAR", "BOAT", "JET", "HELICOPTER", "EMPLACEMENT", "OTHER VEHICLE"};
    private static final String[] INFANTRY_ROLE_LABELS = {"", "SOLDIER", "SQUAD LEADER", "COMMANDER"};
    private static final String[] SEAT_ROLE_LABELS = {"", "DRIVER", "GUNNER", "PASSENGER"};

    private static boolean bit(int word, int n) { return (word >>> n & 1) != 0; }

    /** The play situation the player, context and control-map words give (FpsPad's situation()). */
    static int situation(int pw, int cw, int controlMap) {
        int kind = pw & 7;
        if (kind == 2 && bit(pw, 3) && bit(pw, 5)) return SKYDIVE;
        if (kind <= 1 || kind > 5 || !bit(pw, 3) || bit(pw, 4)) return DEAD;
        if (kind == 2) return FOOT;
        if (kind == 4) return CANOPY;
        if (kind == 5) return LADDER;
        if (bit(pw, 8) || controlMap == 0) return PASSENGER;
        if (controlMap == 2) return JET;
        if (controlMap == 3) return HELI;
        boolean driver = bit(pw, 7);
        if (controlMap == 4) return driver ? BOAT : GUNNER;
        int seatCount = (pw >>> 20) & 15, vtype = (cw >>> 16) & 15, cat = (pw >>> 24) & 7;
        // aircraft gunners use the land map; stationary TOW/AA/MG have a single seat
        if (!driver || cat == 2 || cat == 3 || (seatCount <= 1 && vtype == 15)) return GUNNER;
        // the jeep driver's fire weapon is only the horn
        boolean gun = bit(pw, 9) && vtype != 3 && (bit(pw, 10) || bit(pw, 11) || vtype == 0 || vtype == 1 || vtype == 5);
        return gun ? TANK : CAR;
    }

    /** SCREENS index of a HUD mode: the spawn and squad screens (13 and 14 are the squad name entry, 17-20
     *  the squad leader's map), the commander's (BF2HudManagerConfiguration's isCommanderMode), the rest. */
    static int screenGroup(int hudMode) {
        switch (hudMode) {
            case 1: case 13: case 14: case 17: case 18: case 19: case 20: case 26:
                return 0;
            case 15: case 16: case 21: case 22: case 23: case 24: case 25:
                return 1;
            default:
                return 2;
        }
    }

    /** CLASSES index of the vehicle: by the HUD type, else the category, else the seat count (vanilla tweaks
     *  use types 0-6; a vehicle with no type reports 15: stationary weapons are 'gun', civilian cars 'other'). */
    static int vehicleClass(int pw, int cw) {
        switch ((cw >>> 16) & 15) {
            case 0: return C_TANK;
            case 1: return C_APC;
            case 2: return C_HELI;
            case 3: return C_JEEP;
            case 4: return C_JET;
            case 5: return C_AA;
            case 6: return C_BOAT;
            default: break;
        }
        switch ((pw >>> 24) & 7) {
            case 1: return C_BOAT;
            case 2: return C_JET;
            case 3: return C_HELI;
            default: return ((pw >>> 20) & 15) <= 1 ? C_GUN : C_OTHER;
        }
    }

    /** The context as a number: 1 menu; 2 | group << 2 a screen; 3 | class << 2 | role << 6 | seat << 8 play. */
    static int contextCode(int mode, int hudMode, int sit, int pw, int cw) {
        if (mode == MODE_MENU) return 1;
        if (mode == MODE_HUD) return 2 | screenGroup(hudMode) << 2;
        if (sit < FOOT) return 3;                                       // "all"
        int cls, role = 0, seat = 0;
        if (sit <= DEAD) {
            cls = sit - FOOT + 1;
            role = bit(cw, 11) ? 3 : bit(cw, 12) ? 2 : 1;               // commander before squad leader
        } else {
            cls = vehicleClass(pw, cw);
            if (cls != C_GUN) {                                         // an emplacement has no role
                role = sit == GUNNER ? 2 : sit == PASSENGER ? 3 : 1;
                if (role != 1) seat = ((pw >>> 16) & 15) + 1;           // F-key number: seat 0 is F1
            }
        }
        return 3 | cls << 2 | role << 6 | seat << 8;
    }

    /** The tier name of a context code: menu, screen.group, all, class, class.role or class.role.seat. */
    static String contextKey(int code) {
        if ((code & 3) == 1) return "menu";
        if ((code & 3) == 2) return "screen." + SCREENS[Math.min(code >>> 2 & 3, 2)];
        int cls = code >>> 2 & 15, role = code >>> 6 & 3, seat = code >>> 8 & 31;
        if (cls == 0 || cls >= CLASSES.length) return "all";
        String k = CLASSES[cls];
        if (role == 0 || cls == C_GUN) return k;
        if (cls <= C_DEAD) return k + "." + INFANTRY_ROLES[role];
        k += "." + SEAT_ROLES[role];
        return role >= 2 && seat >= 1 && seat <= 16 ? k + "." + seat : k;
    }

    /** The levels of a key, general first: play keys start at "all" (tank.gunner.2: all, tank, tank.gunner,
     *  tank.gunner.2); screens and menus have their own roots (screen.cmdr: screen, screen.cmdr). */
    static String[] chain(String key) {
        List<String> c = new ArrayList<>();
        if (PLAY.equals(domain(key)) && !key.equals("all")) c.add("all");
        for (int i = key.indexOf('.'); i >= 0; i = key.indexOf('.', i + 1)) c.add(key.substring(0, i));
        c.add(key);
        return c.toArray(new String[0]);
    }

    static boolean validTier(String t) {
        if (t == null) return false;
        if (t.equals("all") || t.equals("menu") || t.equals("screen")) return true;
        if (t.startsWith("screen.")) return indexOf(SCREENS, t.substring(7)) >= 0;
        String[] p = t.split("\\.", -1);
        if (p.length > 3) return false;
        int cls = indexOf(CLASSES, p[0]);
        if (cls < 1) return false;
        if (p.length == 1) return true;
        if (cls <= C_DEAD) return p.length == 2 && indexOf(INFANTRY_ROLES, p[1]) > 0;
        if (cls == C_GUN) return false;
        int role = indexOf(SEAT_ROLES, p[1]);
        if (role < 1) return false;
        return p.length == 2 || (role >= 2 && seatNumber(p[2]) > 0);
    }

    /** 1..16 for "1".."16" (no sign, no leading zero), else 0. */
    private static int seatNumber(String s) {
        if (s.isEmpty() || s.length() > 2 || s.charAt(0) < '1' || s.charAt(0) > '9') return 0;
        if (s.length() == 2 && (s.charAt(1) < '0' || s.charAt(1) > '9')) return 0;
        int n = Integer.parseInt(s);
        return n <= 16 ? n : 0;
    }

    static String domain(String tier) {
        if (tier.equals("menu")) return MENU;
        if (tier.equals("screen") || tier.startsWith("screen.")) return SCREEN;
        return PLAY;
    }

    /** The toolbar's label of a tier: its last part (DRIVER reads PILOT in jets and helicopters). */
    static String tierLabel(String tier) {
        switch (tier) {
            case "all": return "ALL";
            case "screen": return "ALL SCREENS";
            case "screen.spawn": return "SPAWN / SQUAD";
            case "screen.cmdr": return "COMMANDER SCREEN";
            case "screen.other": return "OTHER SCREENS";
            case "menu": return "MENUS";
            default: break;
        }
        String[] p = tier.split("\\.");
        String last = p[p.length - 1];
        int cls = indexOf(CLASSES, p[0]);
        if (p.length == 3 && seatNumber(last) > 0) return "SEAT " + last;
        if (p.length == 1 && cls >= 0) return CLASS_LABELS[cls];
        if (p.length == 2 && cls >= C_FOOT && cls <= C_DEAD && indexOf(INFANTRY_ROLES, last) > 0)
            return INFANTRY_ROLE_LABELS[indexOf(INFANTRY_ROLES, last)];
        if (p.length == 2 && cls > C_DEAD && indexOf(SEAT_ROLES, last) > 0) {
            if (last.equals("driver") && (p[0].equals("jet") || p[0].equals("heli"))) return "PILOT";
            return SEAT_ROLE_LABELS[indexOf(SEAT_ROLES, last)];
        }
        return tier.toUpperCase(Locale.ROOT);
    }

    /** Every key the editor can preview: 15 infantry, 8 classes x (driver, gunner 2-8, passenger 2-8), gun,
     *  3 screens and menu (140). */
    static String[] contextKeys() {
        List<String> k = new ArrayList<>();
        for (int c = C_FOOT; c <= C_DEAD; c++) {
            for (int r = 1; r < INFANTRY_ROLES.length; r++) k.add(CLASSES[c] + "." + INFANTRY_ROLES[r]);
        }
        for (int c = C_TANK; c <= C_OTHER; c++) {
            if (c == C_GUN) continue;
            k.add(CLASSES[c] + ".driver");
            for (int s = 2; s <= 8; s++) k.add(CLASSES[c] + ".gunner." + s);
            for (int s = 2; s <= 8; s++) k.add(CLASSES[c] + ".passenger." + s);
        }
        k.add(CLASSES[C_GUN]);
        for (String s : SCREENS) k.add("screen." + s);
        k.add("menu");
        return k.toArray(new String[0]);
    }

    private static int indexOf(String[] a, String s) {
        for (int i = 0; i < a.length; i++) if (a[i].equals(s)) return i;
        return -1;
    }

    // control ids: stable names written into FpsPad's Btn declarations, never derived from array order
    private static final String ARROWS = "ARROW PAD: moves a zoomed map";
    /** {id, domain, caption} of the 40 built-in controls; the caption says what a slot holds. */
    static final String[][] CONTROLS = {
            {"m.esc", MENU, "ESC"}, {"m.keys", MENU, "KEYS (the keyboard)"},
            {"h.esc", SCREEN, "ESC"}, {"h.yes", SCREEN, "YES"}, {"h.no", SCREEN, "NO"},
            {"h.keys", SCREEN, "KEYS (the keyboard)"}, {"h.enter", SCREEN, "ENTER"},
            {"h.rclick", SCREEN, "R-CLICK: the next tap right-clicks"}, {"h.zoom", SCREEN, "ZOOM"},
            {"h.cmdr", SCREEN, "CMDR"}, {"h.talk", SCREEN, "TALK"}, {"h.up", SCREEN, ARROWS},
            {"h.left", SCREEN, ARROWS}, {"h.right", SCREEN, ARROWS}, {"h.down", SCREEN, ARROWS},
            {"more", PLAY, "MORE: the drawer, holds EDIT HUD"},
            {"orders", PLAY, "ORDERS: squad leaders and the commander"},
            {"cmdr", PLAY, "CMDR: the commander screen"},
            {"talk", PLAY, "TALK: voice to the squad"},
            {"leaders", PLAY, "LEADERS: voice to the leaders"},
            {"fire", PLAY, "FIRE \u00B7 CHUTE skydiving \u00B7 SPAWN when dead"},
            {"rmb", PLAY, "AIM \u00B7 ALT \u00B7 THROW \u00B7 MG \u00B7 TOW \u00B7 MISSILE \u00B7 GUIDED"
                    + " \u00B7 CAMERA \u00B7 MSL/BMB"},
            {"jump", PLAY, "JUMP \u00B7 LET GO on ladders \u00B7 WPN in vehicles"},
            {"reload", PLAY, "RELOAD \u00B7 SMOKE in tanks \u00B7 FLARES or SMOKE for gunners"},
            {"low", PLAY, "CROUCH / PRONE \u00B7 DUCK for gunners \u00B7 LOOK for pilots"},
            {"exit", PLAY, "EXIT \u00B7 EJECT"},
            {"seat", PLAY, "SEAT: tap the next free seat, hold to pick"},
            {"cam", PLAY, "PICKUP on foot \u00B7 CAM in vehicles"},
            {"spot", PLAY, "SPOT: commo rose"},
            {"enter", PLAY, "ENTER a vehicle in reach"},
            {"upper", PLAY, "WPN on foot (fan) \u00B7 left ALT for gunners \u00B7 FLARES for pilots"},
            {"left", PLAY, "left FIRE for gunners and passengers \u00B7 CHUTE skydiving"},
            {"tag", PLAY, "lock tag RUN \u00B7 CRUISE \u00B7 THR (tap to unlock)"},
            {"yes", PLAY, "YES (questions)"}, {"no", PLAY, "NO (questions)"},
            {"gas", PLAY, "GAS (pedals)"},
            {"brake", PLAY, "BRAKE: brake, then reverse (pedals)"},
            {"thrup", PLAY, "THR+ in jets \u00B7 UP in helicopters (pedals)"},
            {"thrdown", PLAY, "THR- in jets \u00B7 DOWN in helicopters (pedals)"},
            {"boost", PLAY, "AB: afterburner (jet pedals)"},
    };
    /** Resolving ignores hide=1 for these, and the editor refuses it: MORE holds EDIT HUD, KEYS the keyboard. */
    static final Set<String> UNHIDEABLE = set("more", "m.keys", "h.keys");
    static final Set<String> NOT_COPYABLE = set("h.up", "h.left", "h.right", "h.down");
    /** The arrow pad, moved and sized as one group. */
    static final Set<String> PAD = set("h.up", "h.left", "h.right", "h.down");
    /** Nothing else presses E: hiding these warns. */
    static final Set<String> NO_OTHER_E = set("exit", "enter");
    private static final Map<String, String[]> CONTROL = new HashMap<>();

    static {
        for (String[] c : CONTROLS) CONTROL.put(c[0], c);
    }

    private static Set<String> set(String... ids) { return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(ids))); }

    /** The domain of a built-in id, null for any other. */
    static String builtInDomain(String id) {
        String[] c = id == null ? null : CONTROL.get(id);
        return c == null ? null : c[1];
    }

    /** What a control holds: a built-in's caption (a copy's: its source's), an added button's action. */
    static String caption(String id) {
        if (isAddedId(id)) return actionLabel(id.substring(1, id.indexOf('#')));
        String[] c = CONTROL.get(isCopyId(id) ? id.substring(0, id.indexOf('#')) : id);
        return c == null ? "" : c[2];
    }

    /** n of a copy or added id: 1..99 without a leading zero. */
    private static boolean validN(String s) {
        int len = s.length();
        if (len < 1 || len > 2 || s.charAt(0) < '1' || s.charAt(0) > '9') return false;
        return len == 1 || (s.charAt(1) >= '0' && s.charAt(1) <= '9');
    }

    /** source#n of a copyable built-in. */
    static boolean isCopyId(String id) {
        int h = id == null ? -1 : id.indexOf('#');
        if (h <= 0 || id.startsWith("+") || !validN(id.substring(h + 1))) return false;
        String src = id.substring(0, h);
        return CONTROL.containsKey(src) && !NOT_COPYABLE.contains(src);
    }

    /** +action#n of a known MORE action. */
    static boolean isAddedId(String id) {
        int h = id == null ? -1 : id.indexOf('#');
        return h > 1 && id.startsWith("+") && cellId(id.substring(1, h)) != 0 && validN(id.substring(h + 1));
    }

    /** The domain an id belongs to (a copy: its source's; an added button: play), or null when it is none. */
    static String idDomain(String id) {
        String d = builtInDomain(id);
        if (d != null) return d;
        if (isCopyId(id)) return builtInDomain(id.substring(0, id.indexOf('#')));
        return isAddedId(id) ? PLAY : null;
    }

    // records
    /** One tier's settings for one control; a field that is not set leaves the decision to the tiers above. */
    static final class Entry {
        float x = Float.NaN, y = Float.NaN;   // fractions of the width and the height, always set together
        int size;                             // 0: not set, else 50-200 %
        int hide = -1;                        // -1: not set, 0: shown, 1: hidden

        boolean empty() { return Float.isNaN(x) && size == 0 && hide < 0; }
    }

    /** A copy or an added button, made at its home tier. */
    static final class Def {
        final String id, tier;
        float x, y;                           // its base place

        Def(String id, String tier, float x, float y) {
            this.id = id;
            this.tier = tier;
            this.x = x;
            this.y = y;
        }

        boolean copy() { return !id.startsWith("+"); }

        /** A copy's control. */
        String source() { return id.substring(0, id.indexOf('#')); }

        /** An added button's MORE action. */
        String action() { return id.substring(1, id.indexOf('#')); }
    }

    /** A control resolved over a chain of tiers. */
    static final class Look {
        boolean exists = true;                   // false: a copy or added button these levels do not have
        boolean hasPlace;                        // x, y set (a def's base place or a level's place)
        float x, y;                              // fractions of the width and the height
        int size = 100;                          // percent
        boolean hide;
        String placeTier, sizeTier, hideTier;    // the level each came from; null: the default
    }

    private final TreeMap<String, TreeMap<String, Entry>> sets = new TreeMap<>();
    private final TreeMap<String, Def> defs = new TreeMap<>();
    private final TreeMap<String, Integer> pedalOpts = new TreeMap<>();
    private boolean newer;
    private int skipped;
    private String note = "ok";

    Entry entry(String tier, String id) {
        TreeMap<String, Entry> t = sets.get(tier);
        return t == null ? null : t.get(id);
    }

    private Entry entryFor(String tier, String id) {
        TreeMap<String, Entry> t = sets.get(tier);
        if (t == null) {
            t = new TreeMap<>();
            sets.put(tier, t);
        }
        Entry e = t.get(id);
        if (e == null) {
            e = new Entry();
            t.put(id, e);
        }
        return e;
    }

    /** Drops the entry once it sets nothing. */
    private void prune(String tier, String id) {
        TreeMap<String, Entry> t = sets.get(tier);
        if (t == null) return;
        Entry e = t.get(id);
        if (e != null && e.empty()) t.remove(id);
        if (t.isEmpty()) sets.remove(tier);
    }

    Def def(String id) { return defs.get(id); }

    /** The control over the tiers chain[0..n-1]. */
    Look resolve(String[] chain, int n, String id) {
        Look l = new Look();
        int from = 0;
        n = Math.min(n, chain.length);
        Def d = defs.get(id);
        if (d != null) {
            int k = Arrays.asList(chain).indexOf(d.tier);
            if (k < 0 || k >= n) {
                l.exists = false;
                return l;
            }
            l.hasPlace = true;
            l.x = d.x;
            l.y = d.y;
            l.placeTier = d.tier;
            from = k;                                       // settings above its home tier mean nothing
        }
        for (int i = from; i < n; i++) {
            Entry e = entry(chain[i], id);
            if (e == null) continue;
            if (!Float.isNaN(e.x)) {
                l.hasPlace = true;
                l.x = e.x;
                l.y = e.y;
                l.placeTier = chain[i];
            }
            if (e.size != 0) {
                l.size = e.size;
                l.sizeTier = chain[i];
            }
            if (e.hide >= 0 && !UNHIDEABLE.contains(id)) {
                l.hide = e.hide == 1;
                l.hideTier = chain[i];
            }
        }
        return l;
    }

    /** The pedal option of the most specific tier in chain[0..n-1] that has one: 0 or 1; -1 when none has. */
    int pedals(String[] chain, int n) {
        for (int i = Math.min(n, chain.length) - 1; i >= 0; i--) {
            Integer v = pedalOpts.get(chain[i]);
            if (v != null) return v;
        }
        return -1;
    }

    /** The copies and added buttons homed in chain[0..n-1], in id order. */
    List<Def> defs(String[] chain, int n) {
        List<String> tiers = Arrays.asList(chain).subList(0, Math.max(0, Math.min(n, chain.length)));
        List<Def> r = new ArrayList<>();
        for (Def d : defs.values()) if (tiers.contains(d.tier)) r.add(d);
        return r;
    }

    List<Def> allDefs() { return new ArrayList<>(defs.values()); }

    /** The tier has an entry for the control, or is its home. */
    boolean setsAt(String tier, String id) {
        Def d = defs.get(id);
        return entry(tier, id) != null || (d != null && d.tier.equals(tier));
    }

    /** A tier deeper than chain[n-1] changes the control. */
    boolean setsDeeper(String[] chain, int n, String id) {
        for (int i = Math.max(0, n); i < chain.length; i++) if (setsAt(chain[i], id)) return true;
        return false;
    }

    /** Any record at this tier or below it (the context sheet's gold dots). */
    boolean touches(String classOrRoot) {
        String below = classOrRoot + ".";
        for (String t : sets.keySet()) if (t.equals(classOrRoot) || t.startsWith(below)) return true;
        for (Def d : defs.values()) if (d.tier.equals(classOrRoot) || d.tier.startsWith(below)) return true;
        for (String t : pedalOpts.keySet()) if (t.equals(classOrRoot) || t.startsWith(below)) return true;
        return false;
    }

    // MORE actions as buttons; the index of CELL_NAMES is FpsPad's CL_* id
    static final String[] CELL_NAMES = {"", "menu", "map", "mapzoom", "map3d", "score", "chatall", "chatteam",
            "chatsquad", "keys", "enter", "cmdr", "newsquad", "sqrose", "yes", "no", "next", "horn", "drop",
            "reload", "console", "rampup", "rampdown", "edit"};      // 0..23; 23 = FpsPad's CL_EDIT
    private static final String[] ACTION_LABELS = {"", "MENU", "MAP", "MAP ZOOM", "3D MAP", "SCORE", "CHAT ALL",
            "CHAT TEAM", "CHAT SQUAD", "KEYS", "ENTER", "CMDR / SQUADS", "NEW SQUAD", "SQ ROSE", "YES", "NO",
            "NEXT WPN", "HORN", "DROP KIT", "RELOAD (SEAT)", "CONSOLE", "RAMP UP", "RAMP DN", "EDIT HUD"};

    /** FpsPad's CL_* id of an action: 1-23, CELL_SLOT + 1..8 for slot1..slot8, CELL_SEAT + 0..7 for
     *  seat1..seat8; 0 when unknown. */
    static int cellId(String action) {
        if (action == null) return 0;
        if (action.length() == 5 && (action.startsWith("slot") || action.startsWith("seat"))) {
            char c = action.charAt(4);
            if (c < '1' || c > '8') return 0;
            return action.startsWith("slot") ? CELL_SLOT + (c - '0') : CELL_SEAT + (c - '1');
        }
        int i = indexOf(CELL_NAMES, action);
        return i > 0 ? i : 0;
    }

    /** The action of a CL_* id, or null. */
    static String cellName(int cl) {
        if (cl >= 1 && cl < CELL_NAMES.length) return CELL_NAMES[cl];
        if (cl > CELL_SLOT && cl <= CELL_SLOT + 8) return "slot" + (cl - CELL_SLOT);
        if (cl >= CELL_SEAT && cl < CELL_SEAT + 8) return "seat" + (cl - CELL_SEAT + 1);
        return null;
    }

    /** The ADD sheet's label of an action. */
    static String actionLabel(String action) {
        int cl = cellId(action);
        if (cl > CELL_SLOT && cl <= CELL_SLOT + 8) return "SLOT " + (cl - CELL_SLOT);
        if (cl >= CELL_SEAT && cl < CELL_SEAT + 8) return "SEAT " + (cl - CELL_SEAT + 1);
        return cl > 0 ? ACTION_LABELS[cl] : String.valueOf(action);
    }

    // the file
    private static final Pattern NUM = Pattern.compile("[0-9]{1,3}(\\.[0-9]{1,6})?"), SIZE = Pattern.compile("[0-9]{1,3}"),
            VERSION_NUM = Pattern.compile("[0-9]{1,9}"), FIELDS = Pattern.compile("[ \t]+");
    private static final Set<String> PLACE_KEYS = set("x", "y"), SET_KEYS = set("x", "y", "size", "hide"),
            OPT_KEYS = set("pedals");

    /** Reads a layout; never throws (a broken text gives an empty model whose note says why). */
    static TouchLayout parse(String text) { return parse(text, false); }

    private static TouchLayout parse(String text, boolean cut) {
        try {
            return read(text, cut);
        } catch (Throwable e) {
            TouchLayout m = new TouchLayout();
            m.note = "error: " + e;
            return m;
        }
    }

    /** Reads files/touch-layout.txt (at most MAX_BYTES, whole lines); never throws. A missing file is note
     *  "none". */
    static TouchLayout load(File f) {
        try {
            if (!f.exists()) {
                TouchLayout m = new TouchLayout();
                m.note = "none";
                return m;
            }
            byte[] buf = new byte[MAX_BYTES + 1];
            int n = 0;
            try (InputStream in = new FileInputStream(f)) {
                for (int r; n < buf.length && (r = in.read(buf, n, buf.length - n)) > 0; ) n += r;
            }
            boolean cut = n > MAX_BYTES;
            if (cut) {                                       // only the whole lines inside the cap
                n = MAX_BYTES;
                while (n > 0 && buf[n - 1] != '\n') n--;
            }
            return parse(new String(buf, 0, n, StandardCharsets.UTF_8), cut);
        } catch (Throwable e) {
            TouchLayout m = new TouchLayout();
            m.note = "error: " + e;
            return m;
        }
    }

    private static TouchLayout read(String text, boolean cut) {
        TouchLayout m = new TouchLayout();
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        String[] lines = text.split("\n", -1);
        int i = 0;
        String header = "";
        while (i < lines.length && header.isEmpty()) header = lines[i++].trim();
        String[] h = FIELDS.split(header);
        if (h.length != 2 || !h[0].equals(HEADER) || !VERSION_NUM.matcher(h[1]).matches() || Integer.parseInt(h[1]) < 1) {
            m.note = "not understood";
            return m;
        }
        if (Integer.parseInt(h[1]) > VERSION) {
            m.newer = true;
            m.note = "newer";
            return m;
        }
        if (cut) m.skipped++;                                // the lines beyond the cap are dropped
        Map<String, Integer> setLines = new HashMap<>();     // "tier id": the set lines merged into the entry
        for (; i < lines.length; i++) {
            String l = lines[i].trim();
            if (l.isEmpty() || l.startsWith("#")) continue;
            if (!m.record(FIELDS.split(l), setLines)) m.skipped++;
        }
        m.settle(setLines);
        m.note = m.skipped == 0 ? "ok" : m.skipped + (m.skipped == 1 ? " line" : " lines") + " skipped";
        return m;
    }

    /** One line; false: it breaks the grammar, has a bad tier, id or value, a domain mismatch or half a place. */
    private boolean record(String[] f, Map<String, Integer> setLines) {
        if (f.length < 3) return false;
        String type = f[0], tier = f[1];
        if (!validTier(tier)) return false;
        if (type.equals("opt")) {
            Map<String, String> v = fields(f, 2, OPT_KEYS);
            if (v == null || !v.containsKey("pedals") || !PLAY.equals(domain(tier))) return false;
            int p = flag(v.get("pedals"));
            if (p < 0) return false;
            pedalOpts.put(tier, p);
            return true;
        }
        String id = f[2];
        if (type.equals("copy") || type.equals("add")) {
            if (type.equals("copy") ? !isCopyId(id) : !isAddedId(id)) return false;
            if (!domain(tier).equals(idDomain(id))) return false;
            Map<String, String> v = fields(f, 3, PLACE_KEYS);
            if (v == null || !v.containsKey("x") || !v.containsKey("y")) return false;
            float x = number(v.get("x")), y = number(v.get("y"));
            if (Float.isNaN(x) || Float.isNaN(y)) return false;
            defs.put(id, new Def(id, tier, x, y));           // a later copy or add of the id replaces it
            return true;
        }
        if (!type.equals("set") || !domain(tier).equals(idDomain(id))) return false;
        Map<String, String> v = fields(f, 3, SET_KEYS);
        if (v == null || v.isEmpty() || v.containsKey("x") != v.containsKey("y")) return false;
        float x = Float.NaN, y = Float.NaN;
        int size = 0, hide = -1;
        if (v.containsKey("x")) {
            x = number(v.get("x"));
            y = number(v.get("y"));
            if (Float.isNaN(x) || Float.isNaN(y)) return false;
        }
        if (v.containsKey("size")) {
            if (!SIZE.matcher(v.get("size")).matches()) return false;
            size = Math.max(SIZE_MIN, Math.min(SIZE_MAX, Integer.parseInt(v.get("size"))));
        }
        if (v.containsKey("hide") && (hide = flag(v.get("hide"))) < 0) return false;
        Entry e = entryFor(tier, id);                        // a later set overwrites field by field
        if (!Float.isNaN(x)) {
            e.x = x;
            e.y = y;
        }
        if (size != 0) e.size = size;
        if (hide >= 0) e.hide = hide;
        String key = tier + " " + id;
        Integer seen = setLines.get(key);
        setLines.put(key, seen == null ? 1 : seen + 1);
        return true;
    }

    /** The key=value fields from index from; unknown keys are ignored. null: a field that is not key=value,
     *  or a known key twice. */
    private static Map<String, String> fields(String[] f, int from, Set<String> known) {
        Map<String, String> r = new HashMap<>();
        for (int i = from; i < f.length; i++) {
            int eq = f[i].indexOf('=');
            if (eq <= 0 || eq == f[i].length() - 1) return null;
            String k = f[i].substring(0, eq);
            if (!known.contains(k)) continue;
            if (r.put(k, f[i].substring(eq + 1)) != null) return null;
        }
        return r;
    }

    /** A place fraction: [0-9]{1,3}(.[0-9]{1,6})? (no NaN, Infinity, hex or suffix), clamped and rounded. */
    private static float number(String s) { return NUM.matcher(s).matches() ? round4(Float.parseFloat(s)) : Float.NaN; }

    private static int flag(String s) { return s.equals("0") ? 0 : s.equals("1") ? 1 : -1; }

    /** After the last line: the caps (in id order), then the sets of copies and added buttons: dropped with no
     *  def or above its home (they could never apply), and a place at the home moves the def. */
    private void settle(Map<String, Integer> setLines) {
        int kept = 0;
        Map<String, Integer> perSource = new HashMap<>();
        for (Iterator<Def> it = defs.values().iterator(); it.hasNext(); ) {
            Def d = it.next();
            Integer copies = d.copy() ? perSource.get(d.source()) : null;
            int c = copies == null ? 0 : copies;
            if (kept >= MAX_DEFS || c >= MAX_COPIES) {
                it.remove();
                skipped++;
                continue;
            }
            kept++;
            if (d.copy()) perSource.put(d.source(), c + 1);
        }
        for (Iterator<Map.Entry<String, TreeMap<String, Entry>>> ti = sets.entrySet().iterator(); ti.hasNext(); ) {
            Map.Entry<String, TreeMap<String, Entry>> te = ti.next();
            String tier = te.getKey();
            for (Iterator<Map.Entry<String, Entry>> ei = te.getValue().entrySet().iterator(); ei.hasNext(); ) {
                Map.Entry<String, Entry> ee = ei.next();
                String id = ee.getKey();
                if (builtInDomain(id) != null) continue;
                Def d = defs.get(id);
                if (d == null || !atOrBelow(tier, d.tier)) {
                    skipped += setLines.get(tier + " " + id);
                    ei.remove();
                    continue;
                }
                Entry e = ee.getValue();
                if (tier.equals(d.tier) && !Float.isNaN(e.x)) {   // a def has exactly one place at its home
                    d.x = e.x;
                    d.y = e.y;
                    e.x = e.y = Float.NaN;
                    if (e.empty()) ei.remove();
                }
            }
            if (te.getValue().isEmpty()) ti.remove();
        }
    }

    /** The tier is the home or below it: a deeper tier of the home, any play tier under "all", any screen
     *  tier under "screen". */
    static boolean atOrBelow(String tier, String home) {
        if (tier.equals(home) || tier.startsWith(home + ".")) return true;
        return home.equals("all") && PLAY.equals(domain(tier));
    }

    /** Tiers by domain (play, screen, menu), then depth, then name. */
    private static final Comparator<String> TIER_ORDER = new Comparator<String>() {
        @Override
        public int compare(String a, String b) {
            int d = rank(a) - rank(b);
            if (d != 0) return d;
            d = dots(a) - dots(b);
            return d != 0 ? d : a.compareTo(b);
        }

        private int rank(String t) {
            String d = domain(t);
            return d.equals(PLAY) ? 0 : d.equals(SCREEN) ? 1 : 2;
        }

        private int dots(String t) {
            int n = 0;
            for (int i = 0; i < t.length(); i++) if (t.charAt(i) == '.') n++;
            return n;
        }
    };

    /** The canonical text: write(parse(write(m))) equals write(m). */
    String write() {
        StringBuilder b = new StringBuilder(HEADER).append(' ').append(VERSION).append('\n');
        List<Def> ds = new ArrayList<>(defs.values());
        Collections.sort(ds, new Comparator<Def>() {
            @Override
            public int compare(Def a, Def c) {
                int t = TIER_ORDER.compare(a.tier, c.tier);
                return t != 0 ? t : a.id.compareTo(c.id);
            }
        });
        for (Def d : ds) {
            b.append(d.copy() ? "copy " : "add ").append(d.tier).append(' ').append(d.id)
                    .append(" x=").append(num(d.x)).append(" y=").append(num(d.y)).append('\n');
        }
        List<String> tiers = new ArrayList<>(sets.keySet());
        Collections.sort(tiers, TIER_ORDER);
        for (String t : tiers) {
            for (Map.Entry<String, Entry> me : sets.get(t).entrySet()) {
                Entry e = me.getValue();
                b.append("set ").append(t).append(' ').append(me.getKey());
                if (!Float.isNaN(e.x)) b.append(" x=").append(num(e.x)).append(" y=").append(num(e.y));
                if (e.size != 0) b.append(" size=").append(e.size);
                if (e.hide >= 0) b.append(" hide=").append(e.hide);
                b.append('\n');
            }
        }
        tiers = new ArrayList<>(pedalOpts.keySet());
        Collections.sort(tiers, TIER_ORDER);
        for (String t : tiers) b.append("opt ").append(t).append(" pedals=").append(pedalOpts.get(t)).append('\n');
        return b.toString();
    }

    private static String num(float v) { return String.format(Locale.ROOT, "%.4f", v); }

    /** Saves atomically (tmp, fsync, rename); an empty model deletes the file. The old file stays on failure. */
    void save(File f) throws IOException {
        File tmp = new File(f.getPath() + ".tmp");
        if (isEmpty()) {
            tmp.delete();
            if (f.exists() && !f.delete()) throw new IOException("cannot delete " + f);
            return;
        }
        byte[] data = write().getBytes(StandardCharsets.UTF_8);
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(data);
            out.getFD().sync();
        } catch (IOException e) {
            tmp.delete();
            throw e;
        }
        if (!tmp.renameTo(f)) {
            tmp.delete();
            throw new IOException("cannot replace " + f);
        }
    }

    boolean isEmpty() { return sets.isEmpty() && defs.isEmpty() && pedalOpts.isEmpty(); }

    /** The file was made by a newer OpenBF2 (the model is empty; it is kept unless the player changes something). */
    boolean newer() { return newer; }

    /** Lines that were not understood or could never apply. */
    int skipped() { return skipped; }

    /** How the file read: "none", "ok", "N lines skipped", "newer", "not understood" or "error: ...". */
    String note() { return note; }

    String summary() {
        int entries = 0, places = 0, sizes = 0, hidden = 0, copies = 0;
        for (TreeMap<String, Entry> t : sets.values()) {
            for (Entry e : t.values()) {
                entries++;
                if (!Float.isNaN(e.x)) places++;
                if (e.size != 0) sizes++;
                if (e.hide == 1) hidden++;
            }
        }
        for (Def d : defs.values()) if (d.copy()) copies++;
        return (entries + defs.size() + pedalOpts.size()) + " records: " + places + " places, " + sizes + " sizes, "
                + hidden + " hidden, " + copies + " copies, " + (defs.size() - copies) + " added, "
                + pedalOpts.size() + " pedal options";
    }

    // edits (the editor's): every stored float goes through round4; entries that set nothing are removed
    static float clamp01(float v) { return Math.max(0f, Math.min(1f, v)); }

    static float round4(float v) { return Math.round(clamp01(v) * 10000f) / 10000f; }

    /** The id can have settings at the tier: a built-in of the tier's domain, or a def at or above it. */
    private boolean fits(String tier, String id) {
        if (!validTier(tier) || id == null) return false;
        String d = builtInDomain(id);
        if (d != null) return d.equals(domain(tier));
        Def def = defs.get(id);
        return def != null && atOrBelow(tier, def.tier);
    }

    /** A def homed at the tier moves; any other control gets the tier's place. */
    void setPlace(String tier, String id, float x, float y) {
        if (!fits(tier, id)) return;
        Def d = defs.get(id);
        if (d != null && d.tier.equals(tier)) {
            d.x = round4(x);
            d.y = round4(y);
            return;
        }
        Entry e = entryFor(tier, id);
        e.x = round4(x);
        e.y = round4(y);
    }

    /** The tier's place goes (a def at its home keeps its base place). */
    void clearPlace(String tier, String id) {
        Entry e = entry(tier, id);
        if (e == null) return;
        e.x = e.y = Float.NaN;
        prune(tier, id);
    }

    /** s == 0 clears; otherwise 50..200 %. */
    void setSize(String tier, String id, int s) {
        if (s == 0) {
            Entry e = entry(tier, id);
            if (e == null) return;
            e.size = 0;
            prune(tier, id);
            return;
        }
        if (!fits(tier, id)) return;
        entryFor(tier, id).size = Math.max(SIZE_MIN, Math.min(SIZE_MAX, s));
    }

    /** v: -1 clears, 0 shown, 1 hidden (ignored for UNHIDEABLE ids). */
    void setHide(String tier, String id, int v) {
        if (v == -1) {
            Entry e = entry(tier, id);
            if (e == null) return;
            e.hide = -1;
            prune(tier, id);
            return;
        }
        if ((v != 0 && v != 1) || (v == 1 && UNHIDEABLE.contains(id)) || !fits(tier, id)) return;
        entryFor(tier, id).hide = v;
    }

    /** The tier's settings for the control go; a def stays. */
    void resetControl(String tier, String id) {
        TreeMap<String, Entry> t = sets.get(tier);
        if (t == null) return;
        t.remove(id);
        if (t.isEmpty()) sets.remove(tier);
    }

    /** A copy of a built-in (a copy of a copy copies its source) homed at the tier; its id, or null when
     *  refused: not copyable, another domain, or the limits. */
    String addCopy(String tier, String id, float x, float y) {
        if (!validTier(tier) || id == null) return null;
        String src = isCopyId(id) ? id.substring(0, id.indexOf('#')) : id;
        String d = builtInDomain(src);
        if (d == null || NOT_COPYABLE.contains(src) || !d.equals(domain(tier)) || defs.size() >= MAX_DEFS) return null;
        int copies = 0;
        for (Def c : defs.values()) if (c.copy() && c.source().equals(src)) copies++;
        if (copies >= MAX_COPIES) return null;
        return addDef(tier, src + "#", x, y);
    }

    /** A MORE action as a button homed at a play tier; its id, or null when refused. */
    String addAction(String tier, String action, float x, float y) {
        if (!validTier(tier) || !PLAY.equals(domain(tier)) || cellId(action) == 0 || defs.size() >= MAX_DEFS) return null;
        return addDef(tier, "+" + action + "#", x, y);
    }

    /** prefix + the lowest free n. */
    private String addDef(String tier, String prefix, float x, float y) {
        for (int n = 1; n <= 99; n++) {
            String id = prefix + n;
            if (defs.containsKey(id)) continue;
            defs.put(id, new Def(id, tier, round4(x), round4(y)));
            return id;
        }
        return null;
    }

    /** The def and every tier's entry of the id. */
    void delete(String id) {
        defs.remove(id);
        for (Iterator<TreeMap<String, Entry>> it = sets.values().iterator(); it.hasNext(); ) {
            TreeMap<String, Entry> t = it.next();
            t.remove(id);
            if (t.isEmpty()) it.remove();
        }
    }

    /** The tier's entries and pedal option, and every def homed there (with its entries elsewhere). */
    void resetTier(String tier) {
        sets.remove(tier);
        pedalOpts.remove(tier);
        for (Def d : new ArrayList<>(defs.values())) if (d.tier.equals(tier)) delete(d.id);
    }

    void resetAll() {
        sets.clear();
        defs.clear();
        pedalOpts.clear();
    }

    /** v: -1 clears, 0 or 1 sets; play tiers only. */
    void setPedals(String tier, int v) {
        if (!validTier(tier) || !PLAY.equals(domain(tier))) return;
        if (v == -1) pedalOpts.remove(tier);
        else if (v == 0 || v == 1) pedalOpts.put(tier, v);
    }

    // the editor's decisions: LayoutEditor maps touches to these and changes the model through nothing else. The
    // edit goes to T = chain[level]; "current" resolves chain[0..level], "inherited" chain[0..level-1], and a place
    // no level sets is the default centre the editor passes in
    static final int REFUSED = 0, MOVED = 1, SNAPPED = 2, DEF_MOVED = 3, SHOWN = 4, HIDDEN = 5;
    /** The arrow pad's ids, in the order of padMove's and padSize's default arrays. */
    static final String[] PAD_IDS = {"h.up", "h.left", "h.right", "h.down"};

    private static String tierAt(String[] chain, int level) {
        return chain != null && level >= 0 && level < chain.length ? chain[level] : null;
    }

    /** A drop at (x, y), fractions: a def homed at T moves (no snapping at its home); a drop within 0.02 h of the
     *  inherited place clears T's place (SNAPPED); any other sets it (MOVED). */
    int moveTo(String[] chain, int level, String id, float x, float y, float defX, float defY, float w, float h) {
        String t = tierAt(chain, level);
        if (t == null || !fits(t, id)) return REFUSED;
        Def d = defs.get(id);
        if (d != null && d.tier.equals(t)) {
            setPlace(t, id, x, y);
            return DEF_MOVED;
        }
        Look in = resolve(chain, level, id);
        if (nearHome(x, y, in.hasPlace ? in.x : defX, in.hasPlace ? in.y : defY, w, h)) {
            clearPlace(t, id);
            return SNAPPED;
        }
        setPlace(t, id, x, y);
        return MOVED;
    }

    /** A size step of delta percent: the new size (50-200), cleared at T when it equals the inherited one. */
    int sizeStep(String[] chain, int level, String id, int delta) {
        int cur = resolve(chain, level + 1, id).size;
        String t = tierAt(chain, level);
        if (t == null || !fits(t, id)) return cur;
        int next = Math.max(SIZE_MIN, Math.min(SIZE_MAX, cur + delta));
        setSize(t, id, next == resolve(chain, level, id).size ? 0 : next);
        return next;
    }

    /** HIDE / SHOW at T. A hidden control is SHOWN: T's hiding goes, and T shows it when a level above still
     *  hides it. MORE and KEYS are REFUSED, anything else is HIDDEN. */
    int toggleHide(String[] chain, int level, String id) {
        String t = tierAt(chain, level);
        if (t == null || !fits(t, id)) return REFUSED;
        if (resolve(chain, level + 1, id).hide) {
            setHide(t, id, -1);
            if (resolve(chain, level + 1, id).hide) setHide(t, id, 0);
            return SHOWN;
        }
        if (UNHIDEABLE.contains(id)) return REFUSED;
        setHide(t, id, 1);
        return HIDDEN;
    }

    /** The arrow pad dragged by (dx, dy), fractions: every arrow moves by the same delta, cut so that none leaves
     *  0..1 (the pad keeps its shape). A centre within 0.02 h of the inherited one is SNAPPED onto it; T's four
     *  places are then cleared when they equal the inherited ones (they differ only when T spread the pad). */
    int padMove(String[] chain, int level, float dx, float dy, float[] defX, float[] defY, float w, float h) {
        String t = tierAt(chain, level);
        if (t == null || !SCREEN.equals(domain(t)) || defX == null || defY == null || defX.length < 4 || defY.length < 4)
            return REFUSED;
        float[] x = new float[4], y = new float[4], ix = new float[4], iy = new float[4];
        float minX = -1f, maxX = 1f, minY = -1f, maxY = 1f;
        for (int i = 0; i < 4; i++) {
            Look c = resolve(chain, level + 1, PAD_IDS[i]), in = resolve(chain, level, PAD_IDS[i]);
            x[i] = c.hasPlace ? c.x : defX[i];
            y[i] = c.hasPlace ? c.y : defY[i];
            ix[i] = in.hasPlace ? in.x : defX[i];
            iy[i] = in.hasPlace ? in.y : defY[i];
            minX = Math.max(minX, -x[i]);
            maxX = Math.min(maxX, 1f - x[i]);
            minY = Math.max(minY, -y[i]);
            maxY = Math.min(maxY, 1f - y[i]);
        }
        dx = Math.max(minX, Math.min(maxX, dx));
        dy = Math.max(minY, Math.min(maxY, dy));
        float cx = mean(x) + dx, cy = mean(y) + dy, hx = mean(ix), hy = mean(iy);
        boolean snap = nearHome(cx, cy, hx, hy, w, h);
        if (snap) {
            dx += hx - cx;
            dy += hy - cy;
        }
        setPad(t, x, y, dx, dy, ix, iy);
        return snap ? SNAPPED : MOVED;
    }

    /** The arrow pad's size step: s (50-200) for all four, their places spread around the group's centre by s / 100
     *  of the defaults' offsets from the default centre (0.885, 0.76). Sizes and places equal to the inherited ones
     *  are cleared. Returns s. */
    int padSize(String[] chain, int level, int delta, float[] defX, float[] defY) {
        int cur = resolve(chain, level + 1, PAD_IDS[0]).size;
        String t = tierAt(chain, level);
        if (t == null || !SCREEN.equals(domain(t)) || defX == null || defY == null || defX.length < 4 || defY.length < 4)
            return cur;
        int s = Math.max(SIZE_MIN, Math.min(SIZE_MAX, cur + delta));
        float[] x = new float[4], y = new float[4], ix = new float[4], iy = new float[4];
        for (int i = 0; i < 4; i++) {
            Look c = resolve(chain, level + 1, PAD_IDS[i]), in = resolve(chain, level, PAD_IDS[i]);
            x[i] = c.hasPlace ? c.x : defX[i];
            y[i] = c.hasPlace ? c.y : defY[i];
            ix[i] = in.hasPlace ? in.x : defX[i];
            iy[i] = in.hasPlace ? in.y : defY[i];
        }
        float gx = mean(x), gy = mean(y), dcx = mean(defX), dcy = mean(defY);
        for (int i = 0; i < 4; i++) {
            x[i] = gx + (defX[i] - dcx) * s / 100f;
            y[i] = gy + (defY[i] - dcy) * s / 100f;
        }
        setPad(t, x, y, 0f, 0f, ix, iy);
        for (int i = 0; i < 4; i++) setSize(t, PAD_IDS[i], s == resolve(chain, level, PAD_IDS[i]).size ? 0 : s);
        return s;
    }

    /** The four arrows at (x + dx, y + dy) at the tier, or no place there when every one is its inherited place. */
    private void setPad(String t, float[] x, float[] y, float dx, float dy, float[] ix, float[] iy) {
        boolean same = true;
        for (int i = 0; i < 4; i++) {
            if (round4(x[i] + dx) != round4(ix[i]) || round4(y[i] + dy) != round4(iy[i])) same = false;
        }
        for (int i = 0; i < 4; i++) {
            if (same) clearPlace(t, PAD_IDS[i]);
            else setPlace(t, PAD_IDS[i], x[i] + dx, y[i] + dy);
        }
    }

    private static float mean(float[] v) {
        float s = 0f;
        for (int i = 0; i < 4; i++) s += v[i];
        return s / 4f;
    }

    /** Where a copy of the control at (x, y) goes: the mirror (1 - x, y) when its 1.3 r circle stays on screen and
     *  meets no item circle (cx, cy, reach) and not the rect avoid {l, t, r, b}; otherwise freeSpot. x and y are
     *  fractions; r, the circles, the rect and the result are pixels. */
    static float[] copySpot(float x, float y, float r, float[] cx, float[] cy, float[] reach, float w, float h,
                            float[] avoid) {
        float mx = (1f - x) * w, my = y * h, rr = 1.3f * r;
        if (mx - rr >= 0 && mx + rr <= w && my - rr >= 0 && my + rr <= h && !meets(mx, my, rr, cx, cy, reach)
                && !meetsRect(mx, my, rr, avoid)) return new float[] {mx, my};
        return freeSpot(cx, cy, reach, r, w, h, avoid);
    }

    /** The editor's toolbar panel in pixels {l, t, r, b}: 0.40 w wide, centred, 0.18 h high, at the top or the
     *  bottom edge. */
    static float[] toolbarRect(boolean top, float w, float h) {
        return new float[] {0.30f * w, (top ? 0.005f : 0.815f) * h, 0.70f * w, (top ? 0.185f : 0.995f) * h};
    }

    /** The toolbar goes to the top unless the bottom rect meets fewer item circles (cx, cy, reach, pixels) than
     *  the top one; ties go to the top. */
    static boolean toolbarTop(float[] cx, float[] cy, float[] reach, float w, float h) {
        return circlesIn(toolbarRect(false, w, h), cx, cy, reach) >= circlesIn(toolbarRect(true, w, h), cx, cy, reach);
    }

    private static int circlesIn(float[] rect, float[] cx, float[] cy, float[] reach) {
        int n = 0;
        for (int i = 0; cx != null && i < cx.length; i++) if (meetsRect(cx[i], cy[i], reach[i], rect)) n++;
        return n;
    }

    // sample words for the editor's previews (engine Menu/BF2HudManagerUpdate.cpp)
    /** The words of a typical seat of a context; sit is the situation they give (0 for screens and menus). */
    static final class Sample {
        final String key;
        final int mode, sit, hud, map, pw, ww, sw, cw;

        Sample(String key, int mode, int sit, int hud, int map, int pw, int ww, int sw, int cw) {
            this.key = key;
            this.mode = mode;
            this.sit = sit;
            this.hud = hud;
            this.map = map;
            this.pw = pw;
            this.ww = ww;
            this.sw = sw;
            this.cw = cw;
        }
    }

    private static final int ALIVE = 1 << 3, NONE = 4 << 24, NO_TYPE = 15 << 16;   // NONE: no vehicle (category 4)
    /** A weapon that zooms, R useful, a magazine of 30 rounds, slot 3. */
    private static final int FOOT_WW = 1 | 1 << 1 | 1 << 3 | 1 << 6 | 30 << 8 | 3 << 24;
    private static final int ITEMS = 1 << 1 | 1 << 2 | 1 << 3 | 1 << 4;
    /** HUD type, category, control map and seat count by class (tank .. other; gun is the emplacement). */
    private static final int[][] VEHICLES = {{0, 0, 1, 3}, {1, 0, 1, 6}, {5, 0, 1, 2}, {3, 0, 1, 4}, {6, 1, 4, 4},
            {4, 2, 2, 2}, {2, 3, 3, 6}, {15, 0, 1, 1}, {15, 0, 1, 3}};

    /** liveRoles: the live context word's role bits (11 commander, 12 squad leader, 13 in a squad); they fill
     *  the screens and vehicles, while an infantry key brings its own role. */
    static Sample sample(String key, int liveRoles) {
        liveRoles &= 1 << 11 | 1 << 12 | 1 << 13;
        if (key.equals("menu")) return new Sample("menu", MODE_MENU, 0, -1, 0, NONE, 0, 0, NO_TYPE);
        if (SCREEN.equals(domain(key))) {
            int g = key.equals("screen") ? 0 : Math.max(0, indexOf(SCREENS, key.substring(7)));
            int cw = NO_TYPE | liveRoles | (g == 1 ? 1 << 11 : 0);
            return new Sample("screen." + SCREENS[g], MODE_HUD, 0, g == 1 ? 15 : g == 2 ? 9 : 1, 0, NONE, 0, 0, cw);
        }
        String[] p = key.split("\\.");
        int cls = Math.max(C_FOOT, indexOf(CLASSES, p[0]));
        if (cls <= C_DEAD) {
            int role = p.length > 1 ? indexOf(INFANTRY_ROLES, p[1]) : 0;
            if (role <= 0) role = bit(liveRoles, 11) ? 3 : bit(liveRoles, 12) ? 2 : 1;
            int roles = role == 3 ? 1 << 11 : role == 2 ? 1 << 12 | 1 << 13 : 1 << 13;
            String k = CLASSES[cls] + "." + INFANTRY_ROLES[role];
            switch (cls) {
                case C_FOOT:
                    return new Sample(k, MODE_PLAY, FOOT, -1, 0, 2 | ALIVE | 1 << 13 | 1 << 14 | 1 << 15 | NONE, FOOT_WW, 0,
                            roles | ITEMS | NO_TYPE);
                case C_SKYDIVE:
                    return new Sample(k, MODE_PLAY, SKYDIVE, -1, 0, 2 | ALIVE | 1 << 5 | 1 << 6 | NONE, 0, 0,
                            roles | NO_TYPE);
                case C_CANOPY:
                    return new Sample(k, MODE_PLAY, CANOPY, -1, 0, 4 | ALIVE | 1 << 13 | NONE, FOOT_WW, 0,
                            roles | ITEMS | NO_TYPE);
                case C_LADDER:
                    return new Sample(k, MODE_PLAY, LADDER, -1, 0, 5 | ALIVE | 1 << 15 | NONE, FOOT_WW, 0, roles | NO_TYPE);
                default:
                    return new Sample(k, MODE_PLAY, DEAD, -1, 0, 1 | NONE, 0, 0, roles | NO_TYPE);   // the spectator camera
            }
        }
        int[] v = VEHICLES[cls - C_TANK];
        int type = v[0], cat = v[1];
        int role = cls == C_GUN || p.length < 2 ? 1 : Math.max(1, indexOf(SEAT_ROLES, p[1]));
        int seat = role == 1 ? 1 : p.length > 2 && seatNumber(p[2]) > 0 ? seatNumber(p[2]) : 2;
        int count = Math.min(15, Math.max(v[3], seat)), own = seat - 1;
        int base = 3 | ALIVE | 1 << 13 | own << 16 | count << 20 | cat << 24;
        int cw = type << 16 | liveRoles;
        int sw = (count >= 8 ? 0xff : (1 << count) - 1) | (own < 8 ? 1 << (8 + own) : 0);
        String k = cls == C_GUN ? CLASSES[cls] : CLASSES[cls] + "." + SEAT_ROLES[role] + (role == 1 ? "" : "." + seat);
        if (role == 2) {
            int pw = base | 1 << 9 | 1 << 10 | 1 << 12 | (cat == 2 || cat == 3 ? 1 << 11 : 0);
            return new Sample(k, MODE_PLAY, GUNNER, -1, cls == C_BOAT ? 4 : 1, pw, 1 | 1 << 1, sw, cw);
        }
        if (role == 3) return new Sample(k, MODE_PLAY, PASSENGER, -1, 0, base | 1 << 8, FOOT_WW, sw, cw | ITEMS);
        int extra, sit;
        switch (cls) {
            case C_GUN: extra = 1 << 9; sit = GUNNER; break;
            case C_JEEP: extra = 1 << 9; sit = CAR; break;
            case C_BOAT: extra = 1 << 9 | 1 << 10 | 1 << 12; sit = BOAT; break;
            case C_OTHER: extra = 1 << 9 | 1 << 10; sit = TANK; break;
            case C_JET: extra = 1 << 9 | 1 << 10 | 1 << 11 | 1 << 12; sit = JET; break;
            case C_HELI: extra = 1 << 9 | 1 << 10 | 1 << 11 | 1 << 12; sit = HELI; break;
            default: extra = 1 << 9 | 1 << 10 | 1 << 11 | 1 << 12; sit = TANK; break;
        }
        return new Sample(k, MODE_PLAY, sit, -1, v[2], base | 1 << 7 | extra, 1 | 1 << 1, sw, cw);
    }

    // pedals and geometry
    /** A situation in which the pedals can drive: the driver of a land vehicle or a boat, a jet or helicopter pilot. */
    static boolean drivable(int sit) {
        return sit == TANK || sit == CAR || sit == BOAT || sit == JET || sit == HELI;
    }

    /** The launcher's pedal bit (TouchSettings.pedals) for a situation: 1 land vehicles and boats, 2 jets,
     *  4 helicopters; 0 where pedals never drive. */
    static int pedalFamily(int sit) {
        if (sit == TANK || sit == CAR || sit == BOAT) return 1;
        return sit == JET ? 2 : sit == HELI ? 4 : 0;
    }

    /** The keys the pedals hold. family 0: land and sea, 1: jet, 2: helicopter without altitude hold. BRAKE wins,
     *  because BF2 lets W win when both are down; Shift (afterburner) only in a jet. */
    static int pedalKeys(int family, boolean gas, boolean brake, boolean boost) {
        if (brake) return K_S;
        if (family == 1 && boost) return K_W | K_SHIFT;
        return gas ? K_W : 0;
    }

    /** A helicopter's climb push with altitude hold: DOWN wins; +-1 is the stick's full push, 8 m/s. */
    static float pedalClimb(boolean up, boolean down) { return down ? -1f : up ? 1f : 0f; }

    /** A centre (x, y as fractions) within 0.02 h of (hx, hy), measured in pixels. */
    static boolean nearHome(float x, float y, float hx, float hy, float w, float h) {
        float dx = (x - hx) * w, dy = (y - hy) * h, r = 0.02f * h;
        return dx * dx + dy * dy <= r * r;
    }

    /** A free place in pixels for a new button of radius r: the first candidate (rows 0.30-0.75 h, then columns
     *  from the middle out) whose 1.3 r circle stays on screen and meets no circle (cx, cy, reach) and not the
     *  rect avoid {l, t, r, b}; otherwise the middle of the screen. */
    static float[] freeSpot(float[] cx, float[] cy, float[] reach, float r, float w, float h, float[] avoid) {
        final float[] ys = {0.30f, 0.45f, 0.60f, 0.75f}, xs = {0.50f, 0.58f, 0.42f, 0.66f, 0.34f};
        float rr = 1.3f * r;
        for (float fy : ys) {
            for (float fx : xs) {
                float x = fx * w, y = fy * h;
                if (x - rr < 0 || x + rr > w || y - rr < 0 || y + rr > h) continue;
                if (meets(x, y, rr, cx, cy, reach) || meetsRect(x, y, rr, avoid)) continue;
                return new float[] {x, y};
            }
        }
        return new float[] {0.5f * w, 0.5f * h};
    }

    private static boolean meets(float x, float y, float rr, float[] cx, float[] cy, float[] reach) {
        for (int i = 0; cx != null && i < cx.length; i++) {
            float dx = x - cx[i], dy = y - cy[i], s = rr + reach[i];
            if (dx * dx + dy * dy < s * s) return true;
        }
        return false;
    }

    private static boolean meetsRect(float x, float y, float rr, float[] a) {
        if (a == null) return false;
        float dx = x - Math.max(a[0], Math.min(a[2], x)), dy = y - Math.max(a[1], Math.min(a[3], y));
        return dx * dx + dy * dy < rr * rr;
    }

    /** What a sample shows, filled by FpsPad's preview() for the editor. */
    static final class Preview {
        String[] ids;                                 // FpsPad's controls that have an id, in its order
        float[] fx, fy;                               // their default centres
        boolean[] shown;                              // what the sample shows
        String[] labels;
        float[] fr;
        final boolean[] cellShown = new boolean[48];  // MORE's cells by CL_* id
        final String[] cellLabels = new String[48];
        int sit;                                      // the situation the words gave
        boolean stick;                                // it has a left stick
    }
}
