package io.github.estebansa19.upkeep.region;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.zip.Adler32;

/**
 * Unpacks zlib data in about 60% of the time java.util.zip needs, and that is most of what reading a world takes. It only has to
 * handle healthy data: for anything unusual it gives up, and the caller asks java.util.zip. Not thread-safe.
 */
final class Inflate {
    private static final VarHandle LONG = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);
    /** The longest match, and room to write 8 bytes at a time past its end. */
    private static final int ROOM = 258 + 24;

    // A table is indexed with the next bits of the input. An entry holds a value (upper 16 bits), what it is or how many extra
    // bits follow it (8 bits), and how many bits its code takes (lower 8 bits). Codes too long for the table continue in another one behind it.
    private static final int LITERAL = 0x8000, END = 0x4000, LONGER = 0x2000, BAD = 0x1000, EXTRA = 0x0f00;
    private static final int LITERAL_BITS = 11, DISTANCE_BITS = 8;
    private static final int[] LENGTHS = new int[288], DISTANCES = new int[32], LITERAL_LENGTHS_ORDER = { 16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15 };
    private static final int[] PLAIN = new int[19];

    static {
        for (int i = 0; i < 256; i++) LENGTHS[i] = i << 16 | LITERAL;
        LENGTHS[256] = END;
        for (int i = 257, base = 3; i < 285; i++) {
            int extra = Math.max(0, (i - 261) / 4);
            LENGTHS[i] = base << 16 | extra << 8;
            base += 1 << extra;
        }
        LENGTHS[285] = 258 << 16;
        LENGTHS[286] = LENGTHS[287] = BAD;
        for (int i = 0, base = 1; i < 30; i++) {
            int extra = Math.max(0, i / 2 - 1);
            DISTANCES[i] = base << 16 | extra << 8;
            base += 1 << extra;
        }
        DISTANCES[30] = DISTANCES[31] = BAD;
        for (int i = 0; i < 19; i++) PLAIN[i] = i << 16;
    }

    private final int[] literals = new int[(1 << LITERAL_BITS) + (1 << 15)], distances = new int[(1 << DISTANCE_BITS) + (1 << 15)], codes = new int[1 << 7];
    private final byte[] lengths = new byte[320];
    private final Adler32 adler = new Adler32();
    private byte[] in = new byte[1 << 14];
    byte[] out = new byte[1 << 18];

    private int at, bitCount; // the next byte of the input, and how many bits before it are still in `bits`
    private long bits;

    /** Unpacks into {@link #out} and returns the length, or -1 when this isn't plain healthy zlib data. */
    int unpack(byte[] packed) {
        int size = packed.length;
        if (size < 6 || (packed[0] & 0x0f) != 8 || (packed[0] & 0xf0) > 0x70 || (packed[1] & 0x20) != 0 || ((packed[0] & 0xff) << 8 | packed[1] & 0xff) % 31 != 0) return -1;
        if (in.length < size + 16) in = new byte[size * 2];
        System.arraycopy(packed, 0, in, 0, size);
        Arrays.fill(in, size, size + 16, (byte) 0); // so 8 bytes can be read at once up to the end
        at = 2;
        bitCount = 0;
        bits = 0;
        int length = 0;
        try {
            for (boolean last = false; !last && length >= 0; ) {
                refill();
                last = take(1) == 1;
                length = switch (take(2)) {
                    case 0 -> stored(length);
                    case 1 -> { fixedCodes(); yield compressed(length); }
                    case 2 -> readCodes() ? compressed(length) : -1;
                    default -> -1;
                };
            }
        } catch (IndexOutOfBoundsException e) {
            return -1; // ran past the end of the input, or a match starts before the output
        }
        int end = at - (bitCount >> 3);
        if (length < 0 || end + 4 > size) return -1;
        adler.reset();
        adler.update(out, 0, length);
        int expected = (in[end] & 0xff) << 24 | (in[end + 1] & 0xff) << 16 | (in[end + 2] & 0xff) << 8 | in[end + 3] & 0xff;
        return (int) adler.getValue() == expected ? length : -1;
    }

    /** Afterwards at least 56 bits are there. */
    private void refill() {
        bits |= (long) LONG.get(in, at) << bitCount;
        at += 63 - bitCount >>> 3;
        bitCount |= 56;
    }

    private int take(int n) {
        int value = (int) bits & (1 << n) - 1;
        bits >>>= n;
        bitCount -= n;
        return value;
    }

    private int stored(int length) {
        at -= bitCount >> 3;
        bits = bitCount = 0;
        int n = in[at] & 0xff | (in[at + 1] & 0xff) << 8, inverted = in[at + 2] & 0xff | (in[at + 3] & 0xff) << 8;
        if ((n ^ inverted) != 0xffff) return -1;
        while (out.length < length + n + ROOM) grow();
        System.arraycopy(in, at + 4, out, length, n);
        at += 4 + n;
        return length + n;
    }

    private void grow() { out = Arrays.copyOf(out, out.length * 2); }

    private int compressed(int length) {
        final int[] literals = this.literals, distances = this.distances;
        final byte[] in = this.in;
        byte[] out = this.out;
        long bits = this.bits;
        int at = this.at, bitCount = this.bitCount, limit = out.length - ROOM;
        while (true) {
            if (length > limit) { grow(); out = this.out; limit = out.length - ROOM; }
            bits |= (long) LONG.get(in, at) << bitCount;
            at += 63 - bitCount >>> 3;
            bitCount |= 56;
            int e = literals[(int) bits & (1 << LITERAL_BITS) - 1];
            if ((e & LITERAL) != 0) { // often several in a row
                out[length++] = (byte) (e >>> 16);
                bits >>>= e;
                bitCount -= e & 0xff;
                e = literals[(int) bits & (1 << LITERAL_BITS) - 1];
                if ((e & LITERAL) != 0) {
                    out[length++] = (byte) (e >>> 16);
                    bits >>>= e;
                    bitCount -= e & 0xff;
                    continue;
                }
                bits |= (long) LONG.get(in, at) << bitCount;
                at += 63 - bitCount >>> 3;
                bitCount |= 56;
            }
            if ((e & LONGER) != 0) e = literals[(e >>> 16) + ((int) (bits >>> LITERAL_BITS) & (1 << (e >> 8 & 15)) - 1)];
            bits >>>= e;
            bitCount -= e & 0xff;
            if ((e & (LITERAL | END | BAD)) != 0) {
                if ((e & LITERAL) != 0) { out[length++] = (byte) (e >>> 16); continue; }
                if ((e & BAD) != 0) return -1;
                break;
            }
            int extra = (e & EXTRA) >> 8, end = length + (e >>> 16) + ((int) bits & (1 << extra) - 1);
            bits >>>= extra;
            bitCount -= extra;

            e = distances[(int) bits & (1 << DISTANCE_BITS) - 1];
            if ((e & LONGER) != 0) e = distances[(e >>> 16) + ((int) (bits >>> DISTANCE_BITS) & (1 << (e >> 8 & 15)) - 1)];
            if ((e & BAD) != 0) return -1;
            bits >>>= e;
            extra = (e & EXTRA) >> 8;
            int distance = (e >>> 16) + ((int) bits & (1 << extra) - 1), from = length - distance;
            bits >>>= extra;
            bitCount -= (e & 0xff) + extra;

            if (distance >= 8) {
                LONG.set(out, length, (long) LONG.get(out, from)); // most matches are short
                LONG.set(out, length + 8, (long) LONG.get(out, from + 8));
                LONG.set(out, length + 16, (long) LONG.get(out, from + 16));
                for (length += 24, from += 24; length < end; length += 8, from += 8) LONG.set(out, length, (long) LONG.get(out, from));
                length = end;
            } else if (distance == 1) {
                Arrays.fill(out, length, end, out[from]);
                length = end;
            } else {
                while (length < end) out[length++] = out[from++];
            }
        }
        this.bits = bits;
        this.at = at;
        this.bitCount = bitCount;
        return length;
    }

    // ------------------------------------------------------------------ codes

    private void fixedCodes() {
        for (int i = 0; i < 288; i++) lengths[i] = (byte) (i < 144 ? 8 : i < 256 ? 9 : i < 280 ? 7 : 8);
        fill(literals, LITERAL_BITS, 0, 288, LENGTHS);
        Arrays.fill(lengths, 0, 32, (byte) 5);
        fill(distances, DISTANCE_BITS, 0, 32, DISTANCES);
    }

    private boolean readCodes() {
        int literalCount = take(5) + 257, distanceCount = take(5) + 1, count = take(4) + 4, all = literalCount + distanceCount;
        if (literalCount > 286 || distanceCount > 30) return false;
        Arrays.fill(lengths, 0, 19, (byte) 0);
        for (int i = 0; i < count; i++) {
            if (bitCount < 3) refill();
            lengths[LITERAL_LENGTHS_ORDER[i]] = (byte) take(3);
        }
        if (!fill(codes, 7, 0, 19, PLAIN)) return false;
        for (int i = 0; i < all; ) {
            refill();
            int e = codes[(int) bits & 127], symbol = e >>> 16;
            if ((e & BAD) != 0) return false;
            take(e & 0xff);
            if (symbol < 16) { lengths[i++] = (byte) symbol; continue; }
            if (symbol == 16 && i == 0) return false;
            int times = symbol == 16 ? 3 + take(2) : symbol == 17 ? 3 + take(3) : 11 + take(7);
            if (i + times > all) return false;
            Arrays.fill(lengths, i, i += times, symbol == 16 ? lengths[i - times - 1] : 0);
        }
        return lengths[256] != 0 && fill(literals, LITERAL_BITS, 0, literalCount, LENGTHS) && fill(distances, DISTANCE_BITS, literalCount, distanceCount, DISTANCES);
    }

    /** Makes the table for symbols whose code lengths are given; false when they don't add up. */
    private boolean fill(int[] table, int tableBits, int from, int symbols, int[] meanings) {
        int[] count = new int[16], next = new int[16];
        for (int i = 0; i < symbols; i++) count[lengths[from + i]]++;
        count[0] = 0;
        int code = 0, used = 0;
        for (int n = 1; n < 16; n++) {
            next[n] = code = code + count[n - 1] << 1;
            used += count[n] << 15 - n;
        }
        boolean single = used == 1 << 14 && count[1] == 1 || used == 0; // a lone code, or none at all: allowed for distances
        if (used != 1 << 15 && !(single && table == distances)) return false;
        int size = 1 << tableBits, end = size;
        Arrays.fill(table, 0, size, BAD);
        for (int symbol = 0; symbol < symbols; symbol++) {
            int n = lengths[from + symbol];
            if (n == 0) continue;
            int reversed = Integer.reverse(next[n]++) >>> 32 - n, entry = meanings[symbol] | n;
            if (n <= tableBits) {
                for (int i = reversed; i < size; i += 1 << n) table[i] = entry;
                continue;
            }
            int start = reversed & size - 1, bits = 15 - tableBits;
            if ((table[start] & LONGER) == 0) {
                table[start] = end << 16 | LONGER | bits << 8;
                Arrays.fill(table, end, end += 1 << bits, BAD);
            }
            for (int i = reversed >>> tableBits; i < 1 << bits; i += 1 << n - tableBits) table[(table[start] >>> 16) + i] = entry;
        }
        return true;
    }
}
