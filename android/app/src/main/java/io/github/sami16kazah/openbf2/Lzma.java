package io.github.sami16kazah.openbf2;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;

/**
 * A decoder for LZMA and LZMA2 streams without a container, as Inno Setup installers hold them (Android has none).
 * Written from the format's public description. The window is a ring of the dictionary's size, or of the whole
 * output's when that is smaller, so a small file needs little memory.
 */
final class Lzma {
    private static final int STATES = 12, POS_STATES = 16;
    private static final int EOS = -1;

    private final InputStream in;
    private final OutputStream out;
    private final byte[] window;
    private int windowPos, flushed;
    private long written;                        // bytes produced since the dictionary was last reset
    private long total;

    // range decoder
    private int range, code;
    private byte[] chunk;                        // LZMA2: the compressed chunk, read whole
    private int chunkPos, chunkEnd;

    // the model
    private int lc, lpMask, pbMask;
    private int state, rep0, rep1, rep2, rep3;
    private final short[] isMatch = new short[STATES * POS_STATES], isRep = new short[STATES], isRepG0 = new short[STATES],
            isRepG1 = new short[STATES], isRepG2 = new short[STATES], isRep0Long = new short[STATES * POS_STATES];
    private final short[] slots = new short[4 * 64], special = new short[128], align = new short[16];
    private final short[] matchLength = new short[2 + POS_STATES * 8 * 2 + 256], repLength = new short[2 + POS_STATES * 8 * 2 + 256];
    private short[] literals = new short[0];

    private Lzma(InputStream in, OutputStream out, int windowSize) {
        this.in = in;
        this.out = out;
        this.window = new byte[windowSize];
    }

    /** An LZMA stream: its 5 property bytes, then the data; size bytes come out, or up to the end marker with -1. */
    static void lzma(InputStream in, OutputStream out, long size) throws IOException {
        int props = need(in);
        long dictionary = 0;
        for (int i = 0; i < 4; i++) dictionary |= (long) need(in) << (8 * i);
        Lzma d = new Lzma(in, out, window(dictionary, size));
        d.properties(props);
        d.resetModel();
        d.startRange();
        d.decode(size < 0 ? Long.MAX_VALUE : size);
        d.flush();
    }

    /** An LZMA2 stream that makes size bytes: its dictionary byte, then the chunks. */
    static void lzma2(InputStream in, OutputStream out, long size) throws IOException {
        int bits = need(in);
        if (bits > 40) throw new IOException("bad dictionary size");
        long dictionary = bits == 40 ? 0xFFFFFFFFL : (long) (2 | (bits & 1)) << (bits / 2 + 11);
        Lzma d = new Lzma(in, out, window(dictionary, size));
        d.chunks(size);
        d.flush();
    }

    private static int window(long dictionary, long size) throws IOException {
        long n = Math.max(dictionary, 4096);
        if (size >= 0) n = Math.min(n, Math.max(size, 4096));
        if (n > (1 << 28)) throw new IOException("the archive needs too much memory (" + (n >> 20) + " MB)");
        return (int) n;
    }

    private static int need(InputStream in) throws IOException {
        int b = in.read();
        if (b < 0) throw new EOFException("the file is cut short");
        return b;
    }

    // ---- LZMA2 --------------------------------------------------------------------------------------------

    private void chunks(long size) throws IOException {
        while (total < size) {
            int control = need(in);
            if (control == 0) break;
            if (control < 0x80) {                                    // stored: 1 resets the dictionary, 2 does not
                if (control > 2) throw new IOException("bad data");
                if (control == 1) written = 0;
                int n = (need(in) << 8 | need(in)) + 1;
                while (n > 0) {
                    int part = Math.min(n, window.length - windowPos);
                    readFully(window, windowPos, part);
                    advance(part);
                    n -= part;
                }
                continue;
            }
            int unpacked = ((control & 0x1F) << 16 | need(in) << 8 | need(in)) + 1;
            int packed = (need(in) << 8 | need(in)) + 1;
            int reset = control >> 5 & 3;                            // 0 nothing, 1 state, 2 + properties, 3 + dictionary
            if (reset == 3) written = 0;
            if (reset >= 2) properties(need(in));
            if (reset >= 1) resetModel();
            if (chunk == null) chunk = new byte[1 << 16];
            readFully(chunk, 0, packed);
            chunkPos = 0;
            chunkEnd = packed;
            startRange();
            decode(unpacked);
        }
        if (total != size) throw new IOException("the file ends early");
    }

    private void readFully(byte[] b, int off, int len) throws IOException {
        while (len > 0) {
            int n = in.read(b, off, len);
            if (n <= 0) throw new EOFException("the file is cut short");
            off += n;
            len -= n;
        }
    }

    private void advance(int n) throws IOException {
        windowPos += n;
        written += n;
        total += n;
        if (windowPos == window.length) flush();
    }

    private void flush() throws IOException {
        if (windowPos > flushed) out.write(window, flushed, windowPos - flushed);
        if (windowPos == window.length) windowPos = 0;
        flushed = windowPos;
    }

    // ---- the range decoder ----------------------------------------------------------------------------------

    private int next() throws IOException {
        if (chunk == null) return need(in);
        if (chunkPos == chunkEnd) throw new IOException("bad data");
        return chunk[chunkPos++] & 0xff;
    }

    private void startRange() throws IOException {
        if (next() != 0) throw new IOException("bad data");
        range = -1;
        code = 0;
        for (int i = 0; i < 4; i++) code = code << 8 | next();
    }

    private int bit(short[] probs, int i) throws IOException {
        int p = probs[i], bound = (range >>> 11) * p;
        int r;
        if ((code ^ 0x80000000) < (bound ^ 0x80000000)) {
            range = bound;
            probs[i] = (short) (p + ((2048 - p) >>> 5));
            r = 0;
        } else {
            range -= bound;
            code -= bound;
            probs[i] = (short) (p - (p >>> 5));
            r = 1;
        }
        if ((range & 0xFF000000) == 0) {
            code = code << 8 | (chunk != null && chunkPos < chunkEnd ? chunk[chunkPos++] & 0xff : next());
            range <<= 8;
        }
        return r;
    }

    private int tree(short[] probs, int base, int bits) throws IOException {
        int m = 1;
        for (int i = 0; i < bits; i++) m = m << 1 | bit(probs, base + m);
        return m - (1 << bits);
    }

    private int reverseTree(short[] probs, int base, int bits) throws IOException {
        int m = 1, value = 0;
        for (int i = 0; i < bits; i++) {
            int b = bit(probs, base + m);
            m = m << 1 | b;
            value |= b << i;
        }
        return value;
    }

    private int direct(int bits) throws IOException {
        int value = 0;
        for (int i = 0; i < bits; i++) {
            range >>>= 1;
            code -= range;
            int t = code >> 31;
            code += range & t;
            value = value << 1 | (t + 1);
            if ((range & 0xFF000000) == 0) {
                code = code << 8 | next();
                range <<= 8;
            }
        }
        return value;
    }

    // ---- the model --------------------------------------------------------------------------------------------

    private void properties(int props) throws IOException {
        if (props >= 9 * 5 * 5) throw new IOException("bad data");
        lc = props % 9;
        props /= 9;
        lpMask = (1 << props % 5) - 1;
        pbMask = (1 << props / 5) - 1;
        int size = 0x300 << (lc + props % 5);
        if (literals.length != size) literals = new short[size];
    }

    private void resetModel() {
        for (short[] p : new short[][] {isMatch, isRep, isRepG0, isRepG1, isRepG2, isRep0Long, slots, special, align,
                matchLength, repLength, literals}) Arrays.fill(p, (short) 1024);
        state = rep0 = rep1 = rep2 = rep3 = 0;
    }

    /** probs: a choice, a second choice, 8 low and 8 mid values per position state, 256 high ones. */
    private int length(short[] probs, int posState) throws IOException {
        if (bit(probs, 0) == 0) return 2 + tree(probs, 2 + posState * 8, 3);
        if (bit(probs, 1) == 0) return 10 + tree(probs, 2 + (POS_STATES + posState) * 8, 3);
        return 18 + tree(probs, 2 + POS_STATES * 8 * 2, 8);
    }

    private int distance(int length) throws IOException {
        int slot = tree(slots, Math.min(length - 2, 3) * 64, 6);
        if (slot < 4) return slot;
        int bits = (slot >> 1) - 1, d = (2 | slot & 1) << bits;
        if (slot < 14) return d + reverseTree(special, d - slot, bits);
        return d + (direct(bits - 4) << 4) + reverseTree(align, 0, 4);
    }

    private void decode(long count) throws IOException {
        final byte[] w = window;
        while (count > 0) {
            int posState = (int) written & pbMask, i = state * POS_STATES + posState;
            if (bit(isMatch, i) == 0) {
                int previous = written == 0 ? 0 : w[(windowPos == 0 ? w.length : windowPos) - 1] & 0xff;
                int base = 0x300 * ((((int) written & lpMask) << lc) + (previous >> (8 - lc)));
                int symbol = 1;
                if (state >= 7) {
                    int at = windowPos - rep0 - 1;
                    int match = w[at < 0 ? at + w.length : at] & 0xff, offset = 0x100;
                    while (symbol < 0x100) {
                        match <<= 1;
                        int matchBit = match & offset;
                        int b = bit(literals, base + offset + matchBit + symbol);
                        symbol = symbol << 1 | b;
                        offset &= b == 1 ? matchBit : ~matchBit;
                    }
                } else while (symbol < 0x100) symbol = symbol << 1 | bit(literals, base + symbol);
                w[windowPos] = (byte) symbol;
                advance(1);
                count--;
                state = state < 4 ? 0 : state < 10 ? state - 3 : state - 6;
                continue;
            }
            int length;
            if (bit(isRep, state) == 0) {
                rep3 = rep2;
                rep2 = rep1;
                rep1 = rep0;
                length = length(matchLength, posState);
                rep0 = distance(length);
                state = state < 7 ? 7 : 10;
                if (rep0 == EOS) {
                    if (count > Long.MAX_VALUE / 2) return;           // the end marker of a stream of unknown size
                    throw new IOException("the file ends early");
                }
            } else {
                if (bit(isRepG0, state) == 0) {
                    if (bit(isRep0Long, i) == 0) {
                        state = state < 7 ? 9 : 11;
                        copy(1);
                        count--;
                        continue;
                    }
                } else {
                    int d;
                    if (bit(isRepG1, state) == 0) d = rep1;
                    else {
                        if (bit(isRepG2, state) == 0) d = rep2;
                        else {
                            d = rep3;
                            rep3 = rep2;
                        }
                        rep2 = rep1;
                    }
                    rep1 = rep0;
                    rep0 = d;
                }
                length = length(repLength, posState);
                state = state < 7 ? 8 : 11;
            }
            if (length > count) throw new IOException("bad data");
            copy(length);
            count -= length;
        }
    }

    private void copy(int length) throws IOException {
        if (rep0 < 0 || rep0 >= written || rep0 >= window.length) throw new IOException("bad data");
        final byte[] w = window;
        while (length > 0) {
            int from = windowPos - rep0 - 1;
            if (from < 0) from += w.length;
            int n = Math.min(length, Math.min(w.length - windowPos, w.length - from));
            if (rep0 + 1 >= n) System.arraycopy(w, from, w, windowPos, n);
            else for (int k = 0, to = windowPos; k < n; k++) w[to++] = w[from++];
            advance(n);
            length -= n;
        }
    }
}
