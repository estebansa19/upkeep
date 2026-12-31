package io.github.estebansa19.upkeep.select;

import java.util.HashMap;
import java.util.Map;

/** A set of chunks, stored as one 1024-bit mask per 32x32 region (128 bytes, however many of its chunks are in the set). */
public final class ChunkSet {
    private static final int WORDS = 16;

    @FunctionalInterface
    public interface ChunkVisitor { void visit(int cx, int cz); }

    private final Map<Long, long[]> regions = new HashMap<>();
    private Last last; // the next question is mostly about the same region; one object, so other threads see both parts or none

    private record Last(long key, long[] mask) {}

    /** A region's mask, or null. */
    private long[] mask(int cx, int cz) {
        long key = key(cx >> 5, cz >> 5);
        Last known = last;
        if (known != null && known.key == key) return known.mask;
        long[] mask = regions.get(key);
        if (mask != null) last = new Last(key, mask);
        return mask;
    }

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
        long[] mask = mask(cx, cz);
        if (mask == null) regions.put(key(cx >> 5, cz >> 5), mask = new long[WORDS]);
        int i = index(cx, cz);
        long bit = 1L << (i & 63);
        if ((mask[i >> 6] & bit) != 0) return false;
        mask[i >> 6] |= bit;
        return true;
    }

    public void remove(int cx, int cz) {
        long[] mask = mask(cx, cz);
        if (mask == null) return;
        int i = index(cx, cz);
        mask[i >> 6] &= ~(1L << (i & 63));
    }

    public boolean contains(int cx, int cz) {
        long[] mask = mask(cx, cz);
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

    /** The chunks of one region: bit i is the chunk with that index. */
    @FunctionalInterface
    public interface RegionVisitor { void visit(int rx, int rz, long[] mask); }

    /** Much faster than chunk by chunk. The masks are only for reading. */
    public void forEachRegion(RegionVisitor visitor) { regions.forEach((k, mask) -> visitor.visit(keyX(k), keyZ(k), mask)); }

    /** Takes over a mask as all there is in a region. */
    public void addRegion(int rx, int rz, long[] mask) {
        regions.put(key(rx, rz), mask);
        last = null;
    }

    /** Every chunk within {@code margin} chunks of this set (corners included), this set included. */
    public ChunkSet grown(int margin) {
        if (margin < 0 || margin > 16) throw new IllegalArgumentException("a margin of " + margin);
        ChunkSet wide = new ChunkSet(), out = new ChunkSet();
        forEachRow((rx, z, row) -> {
            long middle = (row & 0xffffffffL) << 16, spread = middle; // 16 chunks of the regions at both sides
            for (int d = 1; d <= margin; d++) spread |= middle << d | middle >>> d;
            wide.addRow(rx - 1, z, (int) (spread << 16));
            wide.addRow(rx, z, (int) (spread >>> 16));
            wide.addRow(rx + 1, z, (int) (spread >>> 48));
        });
        wide.forEachRow((rx, z, row) -> { for (int d = -margin; d <= margin; d++) out.addRow(rx, z + d, row); });
        return out;
    }

    /** 32 chunks next to each other: bit i is chunk rx * 32 + i, cz. */
    @FunctionalInterface
    private interface RowVisitor { void visit(int rx, int cz, int row); }

    private void forEachRow(RowVisitor visitor) {
        regions.forEach((k, mask) -> {
            for (int z = 0; z < 32; z++) {
                int row = (int) (mask[z >> 1] >>> ((z & 1) << 5));
                if (row != 0) visitor.visit(keyX(k), (keyZ(k) << 5) + z, row);
            }
        });
    }

    private void addRow(int rx, int cz, int row) {
        if (row == 0) return;
        int z = cz & 31;
        regions.computeIfAbsent(key(rx, cz >> 5), k -> new long[WORDS])[z >> 1] |= (row & 0xffffffffL) << ((z & 1) << 5);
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
        addRegion(rx, rz, mask);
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
