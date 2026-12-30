package io.github.estebansa19.upkeep.region;

import io.github.estebansa19.upkeep.job.Moves;

import java.io.*;
import java.nio.file.*;
import java.util.List;

/** Writes a fresh, compact region file from chunks given as stored bytes. */
public final class RegionWriter {
    private RegionWriter() {}

    /** One chunk to write: index 0..1023 in the region, stored form, original timestamp. */
    public record Entry(int index, RegionFile.RawChunk chunk, int timestamp) {}

    /** Replaces a region file, or deletes it when {@code entries} is empty. */
    public static void replace(Path file, int rx, int rz, List<Entry> entries) throws IOException {
        if (entries.isEmpty()) { Files.delete(file); return; }
        for (Entry e : entries) // an external chunk may fit in the region now; write() makes the files that are still needed
            Files.deleteIfExists(external(file, rx * 32 + (e.index() & 31), rz * 32 + (e.index() >> 5)));
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        write(tmp, rx, rz, entries);
        Moves.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
    }

    private static Path external(Path region, int cx, int cz) { return region.resolveSibling("c." + cx + "." + cz + ".mcc"); }

    /**
     * Writes {@code entries} to {@code out}. Chunks too large for 255 sectors (or already external)
     * go to c.X.Z.mcc next to the region file, as Minecraft does.
     */
    public static void write(Path out, int rx, int rz, List<Entry> entries) throws IOException {
        int[] loc = new int[1024], ts = new int[1024];
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        int sector = 2;
        for (Entry e : entries) {
            RegionFile.RawChunk c = e.chunk();
            int cx = rx * 32 + (e.index() & 31), cz = rz * 32 + (e.index() >> 5);
            boolean external = c.external() || c.data().length + 5 > 255 * RegionFile.SECTOR;
            ByteArrayOutputStream one = new ByteArrayOutputStream();
            DataOutputStream d = new DataOutputStream(one);
            if (external) {
                Files.write(external(out, cx, cz), c.data());
                d.writeInt(1);
                d.writeByte(c.compression() | RegionFile.EXTERNAL_FLAG);
            } else {
                d.writeInt(c.data().length + 1);
                d.writeByte(c.compression());
                d.write(c.data());
            }
            int size = one.size();
            int sectors = (size + RegionFile.SECTOR - 1) / RegionFile.SECTOR;
            body.write(one.toByteArray());
            body.write(new byte[sectors * RegionFile.SECTOR - size]);
            loc[e.index()] = sector << 8 | sectors;
            ts[e.index()] = e.timestamp();
            sector += sectors;
        }
        try (DataOutputStream f = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(out)))) {
            for (int v : loc) f.writeInt(v);
            for (int v : ts) f.writeInt(v);
            body.writeTo(f);
        }
    }
}
