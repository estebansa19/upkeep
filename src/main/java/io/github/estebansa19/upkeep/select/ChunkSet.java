package io.github.estebansa19.upkeep.select;

import java.util.HashMap;
import java.util.Map;

/** A set of chunks, stored as one 1024-bit mask per 32x32 region (128 bytes, however many of its chunks are in the set). */
public final class ChunkSet {
    private static final int WORDS = 16;

    @FunctionalInterface
    public interface ChunkVisitor { void visit(int cx, int cz); }

    private final Map<Long, long[]> regions = new HashMap<>();

    public static ChunkSet of(int... coordinates) {
        ChunkSet set = new ChunkSet();
        for (int i = 0; i < coordinates.length; i += 2) set.add(coordinates[i], coordinates[i + 1]);
        return set;
    }

    /** Packs two coordinates (chunk or region) into one map key. */
    public static long key(int x, int z) { return ((long) x << 32) ^ (z & 0xffffffffL); }
    public static int keyX(long key) { return (int) (key >> 32); }
    public static int keyZ(long key) { return (int) key; }

    /** Index 0..1023 of a chunk inside its region. */
    public static int index(int cx, int cz) { return (cx & 31) | ((cz & 31) << 5); }

    /** Adds a chunk; true when it was not in the set yet. */
    public boolean add(int cx, int cz) {
        long[] mask = regions.computeIfAbsent(key(cx >> 5, cz >> 5), k -> new long[WORDS]);
        int i = index(cx, cz);
        long bit = 1L << (i & 63);
        if ((mask[i >> 6] & bit) != 0) return false;
        mask[i >> 6] |= bit;
        return true;
    }

    public void remove(int cx, int cz) {
        long[] mask = regions.get(key(cx >> 5, cz >> 5));
        if (mask == null) return;
        int i = index(cx, cz);
        mask[i >> 6] &= ~(1L << (i & 63));
    }

    public boolean contains(int cx, int cz) {
        long[] mask = regions.get(key(cx >> 5, cz >> 5));
        if (mask == null) return false;
        int i = index(cx, cz);
        return (mask[i >> 6] >>> (i & 63) & 1) != 0;
    }

    public ChunkSet addAll(ChunkSet other) {
        other.regions.forEach((k, theirs) -> {
            long[] mine = regions.computeIfAbsent(k, x -> new long[WORDS]);
            for (int w = 0; w < WORDS; w++) mine[w] |= theirs[w];
        });
        return this;
    }

    public ChunkSet retainAll(ChunkSet other) {
        regions.forEach((k, mine) -> {
            long[] theirs = other.regions.get(k);
            for (int w = 0; w < WORDS; w++) mine[w] &= theirs == null ? 0 : theirs[w];
        });
        return this;
    }

    public ChunkSet removeAll(ChunkSet other) {
        other.regions.forEach((k, theirs) -> {
            long[] mine = regions.get(k);
            if (mine != null) for (int w = 0; w < WORDS; w++) mine[w] &= ~theirs[w];
        });
        return this;
    }

    public ChunkSet copy() { return new ChunkSet().addAll(this); }

    public int size() {
        int n = 0;
        for (long[] mask : regions.values()) for (long word : mask) n += Long.bitCount(word);
        return n;
    }

    public boolean isEmpty() {
        for (long[] mask : regions.values()) for (long word : mask) if (word != 0) return false;
        return true;
    }

    public void forEach(ChunkVisitor visitor) {
        regions.forEach((k, mask) -> {
            int x0 = keyX(k) << 5, z0 = keyZ(k) << 5;
            for (int w = 0; w < WORDS; w++)
                for (long word = mask[w]; word != 0; word &= word - 1) {
                    int i = (w << 6) + Long.numberOfTrailingZeros(word);
                    visitor.visit(x0 + (i & 31), z0 + (i >> 5));
                }
        });
    }

    /** Every chunk within {@code margin} chunks of this set (corners included), this set included. */
    public ChunkSet grown(int margin) {
        ChunkSet out = new ChunkSet();
        forEach((cx, cz) -> {
            for (int x = cx - margin; x <= cx + margin; x++) for (int z = cz - margin; z <= cz + margin; z++) out.add(x, z);
        });
        return out;
    }

    /** The masks as bytes per region (little endian, bit i = chunk index i), for files and the page. Empty regions are left out. */
    public Map<Long, byte[]> toBytes() {
        Map<Long, byte[]> out = new HashMap<>();
        regions.forEach((k, mask) -> {
            byte[] bytes = new byte[WORDS * 8];
            boolean any = false;
            for (int i = 0; i < bytes.length; i++) {
                bytes[i] = (byte) (mask[i >> 3] >>> ((i & 7) << 3));
                any |= bytes[i] != 0;
            }
            if (any) out.put(k, bytes);
        });
        return out;
    }

    /** Replaces one region's mask. */
    public void setRegion(int rx, int rz, byte[] bytes) {
        if (bytes.length != WORDS * 8) throw new IllegalArgumentException("a region mask has 128 bytes, not " + bytes.length);
        long[] mask = new long[WORDS];
        for (int i = 0; i < bytes.length; i++) mask[i >> 3] |= (bytes[i] & 0xffL) << ((i & 7) << 3);
        regions.put(key(rx, rz), mask);
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof ChunkSet other)) return false;
        return copy().removeAll(other).isEmpty() && other.copy().removeAll(this).isEmpty();
    }

    @Override
    public int hashCode() { return size(); }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("[");
        forEach((cx, cz) -> sb.append(sb.length() > 1 ? " " : "").append(cx).append(',').append(cz));
        return sb.append(']').toString();
    }
}
