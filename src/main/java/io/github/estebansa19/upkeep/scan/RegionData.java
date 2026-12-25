package io.github.estebansa19.upkeep.scan;

import io.github.estebansa19.upkeep.select.ChunkSet;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** What one region (32x32 chunks) holds, per chunk index 0..1023. Cached on disk next to the map tile. */
public final class RegionData {
    static final int FORMAT = 6; // bump whenever scan results change, so caches are rebuilt

    public static final byte NONE = 0, UNFINISHED = 1, FULL = 2, DAMAGED = 3;

    /** Why a chunk looks like somebody's work (bits, shared with the page). */
    public static final int BUILD = 1, STORAGE = 2, MOBS = 4, PORTAL = 8, PLAYER = 16, END = 32, STRUCTURE = 64;

    /** A structure with parts in a chunk, and the chunk it starts in. */
    public record StructureRef(String structure, int startX, int startZ) {}

    /** Blocks Upkeep has no entry for: a mod's, or newer than its list. */
    record UnknownBlock(int index, String id, int count) {}

    public final int rx, rz;
    public final byte[] state = new byte[1024];
    public final byte[] blending = new byte[1024];       // 1: carries the game's old-chunk mark
    public final byte[] fluidEdges = new byte[1024];     // water or lava at the 1 north, 2 south, 4 west, 8 east edge
    public final int[] dataVersion = new int[1024];
    public final int[] seconds = new int[1024];          // time players spent near it
    public final int[] kilobytes = new int[1024];        // on disk: region, entities and poi
    public final int[] placedBlocks = new int[1024];
    public final int[] workstations = new int[1024];     // containers, beacons, written signs…: block entities players place
    public final int[] filledContainers = new int[1024]; // the ones among them with items inside
    public final int[] ownedMobs = new int[1024];
    public final int[] traders = new int[1024];
    public final int[] placedObjects = new int[1024];    // item frames, armor stands, boats, minecarts
    public final int[] portalBlocks = new int[1024];
    public final Map<Integer, List<StructureRef>> structures = new TreeMap<>();
    public final List<int[]> gatewayExits = new ArrayList<>(); // where used End gateways lead, {x, y, z}
    final List<UnknownBlock> unknownBlocks = new ArrayList<>();
    public long stamp;                                   // sizes and dates of the files this was read from

    public RegionData(int rx, int rz) { this.rx = rx; this.rz = rz; }

    public int cx(int index) { return rx * 32 + (index & 31); }
    public int cz(int index) { return rz * 32 + (index >> 5); }

    private List<byte[]> byteColumns() { return List.of(state, blending, fluidEdges); }

    private List<int[]> intColumns() {
        return List.of(dataVersion, seconds, kilobytes, placedBlocks, workstations, filledContainers, ownedMobs, traders, placedObjects, portalBlocks);
    }

    void write(DataOutputStream out) throws IOException {
        out.writeInt(FORMAT);
        out.writeInt(rx);
        out.writeInt(rz);
        out.writeLong(stamp);
        for (byte[] column : byteColumns()) out.write(column);
        for (int[] column : intColumns()) for (int v : column) out.writeInt(v);
        out.writeInt(structures.size());
        for (Map.Entry<Integer, List<StructureRef>> e : structures.entrySet()) {
            out.writeShort(e.getKey());
            out.writeShort(e.getValue().size());
            for (StructureRef ref : e.getValue()) {
                out.writeUTF(ref.structure());
                out.writeInt(ref.startX());
                out.writeInt(ref.startZ());
            }
        }
        out.writeInt(gatewayExits.size());
        for (int[] exit : gatewayExits) for (int v : exit) out.writeInt(v);
        out.writeInt(unknownBlocks.size());
        for (UnknownBlock b : unknownBlocks) {
            out.writeShort(b.index());
            out.writeUTF(b.id());
            out.writeInt(b.count());
        }
    }

    /** Null when the file was written by another version of Upkeep. */
    static RegionData read(DataInputStream in) throws IOException {
        if (in.readInt() != FORMAT) return null;
        RegionData d = new RegionData(in.readInt(), in.readInt());
        d.stamp = in.readLong();
        for (byte[] column : d.byteColumns()) in.readFully(column);
        for (int[] column : d.intColumns()) for (int i = 0; i < column.length; i++) column[i] = in.readInt();
        for (int n = in.readInt(); n > 0; n--) {
            int index = in.readShort();
            List<StructureRef> refs = new ArrayList<>();
            for (int k = in.readShort(); k > 0; k--) refs.add(new StructureRef(in.readUTF(), in.readInt(), in.readInt()));
            d.structures.put(index, refs);
        }
        for (int n = in.readInt(); n > 0; n--) d.gatewayExits.add(new int[] { in.readInt(), in.readInt(), in.readInt() });
        for (int n = in.readInt(); n > 0; n--) d.unknownBlocks.add(new UnknownBlock(in.readShort(), in.readUTF(), in.readInt()));
        return d;
    }

    public long key(int index) { return ChunkSet.key(cx(index), cz(index)); }
}
