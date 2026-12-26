package io.github.sami16kazah.openbf2;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.CRC32;

/**
 * Reads an Inno Setup 6.0 installer (setup.exe with its setup-1.bin, setup-2.bin...) without running it: the list of
 * its files, and each file's contents checked against the installer's own SHA-1. Project Reality comes as one.
 */
final class InnoInstaller {
    /** A file that can be read at any place. */
    interface Data {
        /** Reads up to len bytes at a position; 0 or less at the end. */
        int read(long at, byte[] b, int off, int len) throws IOException;
    }

    static final class Entry {
        /** The place it is installed to, with "/" ("{app}/mods/pr/mod.desc"). */
        final String path;
        final long size;
        private final int slice;
        private final long start, packed;
        private final byte[] sha1;
        private final boolean program;

        private Entry(String path, byte[] locations, int at) {
            this.path = path;
            slice = i32(locations, at);
            start = i32(locations, at + 8) & 0xFFFFFFFFL;
            size = i64(locations, at + 20);
            packed = i64(locations, at + 28);
            sha1 = Arrays.copyOfRange(locations, at + 36, at + 56);
            program = (i32(locations, at + 72 - 2) >>> 16 & 16) != 0;
        }
    }

    private static final byte[] TABLE = {'r', 'D', 'l', 'P', 't', 'S', (byte) 0xcd, (byte) 0xe6, (byte) 0xd7, 0x7b, 0x0b, 0x2a};
    private static final String VERSION = "Inno Setup Setup Data (6.0.0) (u)";
    private static final int LOCATION = 74, STRINGS = 10, SLICE_HEADER = 12;

    final List<Entry> files = new ArrayList<>();

    /** Reads the file list of setup.exe. */
    InnoInstaller(Data setup) throws IOException {
        long header = headerPosition(setup);
        byte[] name = bytes(setup, header, 64);
        int end = 0;
        while (end < name.length && name[end] != 0) end++;
        String version = new String(name, 0, end, StandardCharsets.ISO_8859_1);
        if (!version.equals(VERSION))
            throw new IOException("this installer is of another kind (" + (version.isEmpty() ? "unknown" : version) + ")");
        long[] at = {header + 64};
        byte[] entries = block(setup, at), locations = block(setup, at);
        List<Object[]> found = new ArrayList<>();
        byte[] app = "{app}".getBytes(StandardCharsets.UTF_16LE);
        for (int i = 8; i + app.length < entries.length; i++) {
            if (entries[i] != app[0] || !matches(entries, i, app)) continue;
            for (int options = 4; options <= 5; options++) {
                List<Object[]> chain = chain(entries, i - 8, options, locations.length / LOCATION);
                if (chain.size() > found.size()) found = chain;
            }
            if (found.size() > 100) break;
        }
        for (Object[] f : found) {
            int location = (Integer) f[1];
            if (location >= 0) files.add(new Entry(((String) f[0]).replace('\\', '/'), locations, location * LOCATION));
        }
        if (files.isEmpty()) throw new IOException("the installer's list of files could not be read");
    }

    private static long headerPosition(Data setup) throws IOException {
        byte[] b = new byte[1 << 16];
        for (long at = 0; at < (64L << 20); at += b.length - TABLE.length) {
            int n = fill(setup, at, b);
            for (int i = 0; i + TABLE.length <= n; i++)
                if (b[i] == TABLE[0] && matches(b, i, TABLE)) return i32(bytes(setup, at + i, 36), 32) & 0xFFFFFFFFL;
            if (n < b.length) break;
        }
        throw new IOException("this is not an Inno Setup installer");
    }

    private static boolean matches(byte[] b, int at, byte[] what) {
        if (at + what.length > b.length) return false;
        for (int i = 0; i < what.length; i++) if (b[at + i] != what[i]) return false;
        return true;
    }

    /** One of the header's two parts: checked 4096-byte pieces of an LZMA stream. at: its place, moved past it. */
    private static byte[] block(Data setup, long[] at) throws IOException {
        byte[] head = bytes(setup, at[0], 9);
        if (crc(head, 4, 5) != i32(head, 0)) throw new IOException("setup.exe is damaged");
        byte[] raw = bytes(setup, at[0] + 9, i32(head, 4));
        at[0] += 9 + raw.length;
        ByteArrayOutputStream packed = new ByteArrayOutputStream(raw.length);
        for (int i = 0; i + 4 < raw.length; ) {
            int n = Math.min(4096, raw.length - i - 4);
            if (crc(raw, i + 4, n) != i32(raw, i)) throw new IOException("setup.exe is damaged");
            packed.write(raw, i + 4, n);
            i += 4 + n;
        }
        if (head[8] == 0) return packed.toByteArray();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            Lzma.lzma(new ByteArrayInputStream(packed.toByteArray()), out, -1);
        } catch (EOFException e) {
            throw new IOException("setup.exe is damaged");
        }
        return out.toByteArray();
    }

    /** The file entries that follow each other from a place: {path, location}. Those of an optional task are left out. */
    private static List<Object[]> chain(byte[] b, int at, int options, int locations) {
        List<Object[]> out = new ArrayList<>();
        while (true) {
            String path = null, tasks = null;
            boolean good = true;
            for (int i = 0; i < STRINGS && good; i++) {
                int n = at + 4 <= b.length ? i32(b, at) : -1;
                if (n < 0 || n > 4000 || (n & 1) != 0 || at + 4 + n > b.length) { good = false; break; }
                if (i == 1) path = new String(b, at + 4, n, StandardCharsets.UTF_16LE);
                if (i == 5) tasks = n > 0 ? "" : null;
                at += 4 + n;
            }
            int tail = 20 + 4 + 4 + 8 + 2 + options + 1;
            if (!good || at + tail > b.length) return out;
            int location = i32(b, at + 20);
            if (location < -1 || location >= locations) return out;
            if (tasks == null) out.add(new Object[] {path, location});
            at += tail;
        }
    }

    /** Unpacks one file; slices: setup-1.bin, setup-2.bin... */
    void extract(Entry e, Data[] slices, OutputStream out) throws IOException {
        if (e.program) throw new IOException("Windows programs are not unpacked");
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-1");
        } catch (java.security.NoSuchAlgorithmException x) {
            throw new IOException(x);
        }
        OutputStream checked = new OutputStream() {
            @Override public void write(int b) throws IOException { write(new byte[] {(byte) b}, 0, 1); }
            @Override public void write(byte[] b, int off, int len) throws IOException {
                sha.update(b, off, len);
                out.write(b, off, len);
            }
        };
        Slices in = new Slices(slices, e.slice, e.start, e.packed + 4);
        if (in.read() != 'z' || in.read() != 'l' || in.read() != 'b' || in.read() != 0x1a) throw new IOException("bad data");
        if (e.size > 0) Lzma.lzma2(in, checked, e.size);
        if (!Arrays.equals(sha.digest(), e.sha1)) throw new IOException("the file is damaged");
    }

    /** A stretch of the data that may go on in the next setup-N.bin. */
    private static final class Slices extends InputStream {
        private final Data[] slices;
        private final byte[] buffer = new byte[1 << 17];
        private int slice, at, end;
        private long position, left;

        Slices(Data[] slices, int slice, long position, long length) {
            this.slices = slices;
            this.slice = slice;
            this.position = position;
            this.left = length;
        }

        private boolean more() throws IOException {
            while (left > 0) {
                if (slice >= slices.length || slices[slice] == null)
                    throw new IOException("setup-" + (slice + 1) + ".bin is missing");
                int n = slices[slice].read(position, buffer, 0, (int) Math.min(buffer.length, left));
                if (n > 0) {
                    at = 0;
                    end = n;
                    position += n;
                    left -= n;
                    return true;
                }
                slice++;
                position = SLICE_HEADER;
            }
            return false;
        }

        @Override public int read() throws IOException {
            return at < end || more() ? buffer[at++] & 0xff : -1;
        }

        @Override public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) return 0;
            if (at == end && !more()) return -1;
            int n = Math.min(len, end - at);
            System.arraycopy(buffer, at, b, off, n);
            at += n;
            return n;
        }
    }

    // ---- small things -----------------------------------------------------------------------------------------

    private static int fill(Data d, long at, byte[] b) throws IOException {
        int got = 0, n;
        while (got < b.length && (n = d.read(at + got, b, got, b.length - got)) > 0) got += n;
        return got;
    }

    private static byte[] bytes(Data d, long at, int length) throws IOException {
        if (length < 0 || length > (64 << 20)) throw new IOException("setup.exe is damaged");
        byte[] b = new byte[length];
        if (fill(d, at, b) != length) throw new IOException("setup.exe is cut short");
        return b;
    }

    private static int crc(byte[] b, int off, int len) {
        CRC32 c = new CRC32();
        c.update(b, off, len);
        return (int) c.getValue();
    }

    private static int i32(byte[] b, int at) {
        return b[at] & 0xff | (b[at + 1] & 0xff) << 8 | (b[at + 2] & 0xff) << 16 | (b[at + 3] & 0xff) << 24;
    }

    private static long i64(byte[] b, int at) { return i32(b, at) & 0xFFFFFFFFL | (long) i32(b, at + 4) << 32; }
}
