package io.github.estebansa19.upkeep.scan;

import io.github.estebansa19.upkeep.select.ChunkSet;

import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** What one region (32x32 chunks) holds, per chunk index 0..1023. Remembered on disk by {@link ScanCache}. */
public final class RegionData {
    static final int FORMAT = 9; // bump whenever scan results change, so caches are rebuilt

    public static final byte NONE = 0, UNFINISHED = 1, FULL = 2, DAMAGED = 3;

    /** Why a chunk looks like somebody's work (bits, shared with the page). */
    public static final int BUILD = 1, STORAGE = 2, MOBS = 4, PORTAL = 8, PLAYER = 16, END = 32, STRUCTURE = 64;

    /** A structure with parts in a chunk, and the chunk it starts in. */
    public record StructureRef(String structure, int startX, int startZ) {}

    /** Blocks Upkeep has no entry for: a mod's, or newer than its list. */
    record UnknownBlock(int index, String id, int count) {}

    public final int rx, rz;
    public final byte[] state;
    public final byte[] blending;       // 1: carries the game's old-chunk mark
    public final byte[] fluidEdges;     // water or lava at the 1 north, 2 south, 4 west, 8 east edge
    public final int[] dataVersion;
    public final int[] seconds;         // time players spent near it
    public final int[] kilobytes;       // on disk: region, entities and poi
    public final int[] placedBlocks;
    public final int[] workstations;    // containers, beacons, written signs…: block entities players place
    public final int[] filledContainers; // the ones among them with items inside
    public final int[] ownedMobs;
    public final int[] traders;
    public final int[] placedObjects;   // item frames, armor stands, boats, minecarts
    public final int[] portalBlocks;
    public final int[] colors;          // the map with one pixel (0xRRGGBBAA, as the page wants it) per chunk
    private final byte[][] byteColumns;
    private final int[][] intColumns;
    public final Map<Integer, List<StructureRef>> structures = new TreeMap<>();
    public final List<int[]> gatewayExits = new ArrayList<>(); // where used End gateways lead, {x, y, z}
    final List<UnknownBlock> unknownBlocks = new ArrayList<>();
    public long stamp;                                   // sizes and dates of the files this was read from

    private static final int BYTE_COLUMNS = 3, INT_COLUMNS = 11;
    /** Stands for every column that is empty in a region from the cache: most are. Nobody writes to those regions. */
    private static final int[] NOTHING = new int[1024];

    public RegionData(int rx, int rz) { this(rx, rz, new byte[BYTE_COLUMNS][1024], new int[INT_COLUMNS][1024]); }

    private RegionData(int rx, int rz, byte[][] bytes, int[][] ints) {
        this.rx = rx;
        this.rz = rz;
        byteColumns = bytes;
        intColumns = ints;
        state = bytes[0];
        blending = bytes[1];
        fluidEdges = bytes[2];
        dataVersion = ints[0];
        seconds = ints[1];
        kilobytes = ints[2];
        placedBlocks = ints[3];
        workstations = ints[4];
        filledContainers = ints[5];
        ownedMobs = ints[6];
        traders = ints[7];
        placedObjects = ints[8];
        portalBlocks = ints[9];
        colors = ints[10];
    }

    /** Whether nobody placed anything here that Upkeep knows. */
    boolean untouched() {
        for (int column = 3; column < 10; column++) if (intColumns[column] != NOTHING) return false;
        return true;
    }

    public int cx(int index) { return rx * 32 + (index & 31); }
    public int cz(int index) { return rz * 32 + (index >> 5); }

    /** Most columns are the same number 1024 times, so those are stored as one. */
    void write(DataOutputStream out) throws IOException {
        out.writeInt(rx);
        out.writeInt(rz);
        out.writeLong(stamp);
        for (byte[] column : byteColumns) out.write(column);
        for (int[] column : intColumns) {
            boolean same = true;
            for (int v : column) same &= v == column[0];
            out.writeBoolean(same);
            if (same) out.writeInt(column[0]);
            else for (int v : column) out.writeInt(v);
        }
        List<String> names = structures.values().stream().flatMap(List::stream).map(StructureRef::structure).distinct().toList();
        out.writeInt(names.size());
        for (String name : names) out.writeUTF(name);
        out.writeInt(structures.size());
        for (Map.Entry<Integer, List<StructureRef>> e : structures.entrySet()) {
            out.writeInt(e.getKey());
            out.writeInt(e.getValue().size());
            for (StructureRef ref : e.getValue()) {
                out.writeInt(names.indexOf(ref.structure()));
                out.writeInt(ref.startX());
                out.writeInt(ref.startZ());
            }
        }
        out.writeInt(gatewayExits.size());
        for (int[] exit : gatewayExits) for (int v : exit) out.writeInt(v);
        out.writeInt(unknownBlocks.size());
        for (UnknownBlock b : unknownBlocks) {
            out.writeInt(b.index());
            out.writeUTF(b.id());
            out.writeInt(b.count());
        }
    }

    static RegionData read(ByteBuffer in) {
        int rx = in.getInt(), rz = in.getInt();
        long stamp = in.getLong();
        byte[][] bytes = new byte[BYTE_COLUMNS][1024];
        int[][] ints = new int[INT_COLUMNS][];
        for (byte[] column : bytes) in.get(column);
        for (int c = 0; c < INT_COLUMNS; c++) {
            boolean same = in.get() != 0;
            int value = same ? in.getInt() : 0;
            ints[c] = same && value == 0 ? NOTHING : new int[1024];
            if (same) { if (value != 0) Arrays.fill(ints[c], value); continue; }
            in.asIntBuffer().get(ints[c]);
            in.position(in.position() + 4 * 1024);
        }
        RegionData d = new RegionData(rx, rz, bytes, ints);
        d.stamp = stamp;
        String[] names = new String[in.getInt()];
        for (int i = 0; i < names.length; i++) names[i] = text(in);
        for (int n = in.getInt(); n > 0; n--) {
            int index = in.getInt();
            List<StructureRef> refs = new ArrayList<>();
            for (int k = in.getInt(); k > 0; k--) refs.add(new StructureRef(names[in.getInt()], in.getInt(), in.getInt()));
            d.structures.put(index, refs);
        }
        for (int n = in.getInt(); n > 0; n--) d.gatewayExits.add(new int[] { in.getInt(), in.getInt(), in.getInt() });
        for (int n = in.getInt(); n > 0; n--) d.unknownBlocks.add(new UnknownBlock(in.getInt(), text(in), in.getInt()));
        return d;
    }

    private static String text(ByteBuffer in) {
        byte[] bytes = new byte[in.getShort() & 0xffff];
        in.get(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    public long key(int index) { return ChunkSet.key(cx(index), cz(index)); }
}
