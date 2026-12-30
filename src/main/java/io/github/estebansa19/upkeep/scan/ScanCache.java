package io.github.estebansa19.upkeep.scan;

import io.github.estebansa19.upkeep.job.Moves;
import io.github.estebansa19.upkeep.select.ChunkSet;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.CRC32C;

/**
 * What was found in one dimension, remembered on disk. All of it is in one file, because opening hundreds of files takes longer
 * than reading them. Every region that was read is added at the end, so nothing is lost when Upkeep is closed halfway; the last
 * entry about a region counts. The pictures of the map are files of their own next to it.
 */
final class ScanCache {
    private static final int ENTRY_HEAD = 8; // length and checksum
    /** Outdated entries may take this much before the file is written again. */
    private static final int WASTE = 4 << 20;

    private final Path folder, file;
    private final long source;

    /** {@code source}: what the results depend on besides the world's files. */
    ScanCache(Path folder, long source) {
        this.folder = folder;
        this.file = folder.resolve("regions.dat");
        this.source = source * 31 + RegionData.FORMAT;
    }

    /** Everything remembered, by region; it may be outdated. Starts again when another version wrote it, or with other colors. */
    synchronized Map<Long, RegionData> load() throws IOException {
        Map<Long, RegionData> found = new HashMap<>();
        long used = 8;
        ByteBuffer in = ByteBuffer.wrap(Files.exists(file) ? Files.readAllBytes(file) : new byte[0]);
        if (in.remaining() < 8 || in.getLong() != source) {
            clear();
            return found;
        }
        Map<Long, ByteBuffer> entries = new HashMap<>(); // the last one about each region
        while (in.remaining() >= ENTRY_HEAD) {
            int length = in.getInt(), checksum = in.getInt();
            if (length <= 0 || length > in.remaining() || checksum(in.slice(in.position(), length)) != checksum) break; // cut off by a crash
            ByteBuffer entry = in.slice(in.position(), length);
            in.position(in.position() + length);
            ByteBuffer before = entries.put(ChunkSet.key(entry.getInt(0), entry.getInt(4)), entry);
            used += ENTRY_HEAD + length - (before == null ? 0 : ENTRY_HEAD + before.capacity());
        }
        entries.values().parallelStream().map(RegionData::read).toList().forEach(data -> found.put(ChunkSet.key(data.rx, data.rz), data));
        if (in.hasRemaining() || in.capacity() - used > WASTE) rewrite(found.values()); // also when it ends in the middle of an entry
        return found;
    }

    synchronized void add(RegionData data) throws IOException {
        Files.write(file, entry(data), StandardOpenOption.APPEND);
    }

    private void rewrite(Collection<RegionData> all) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(ByteBuffer.allocate(8).putLong(source).array());
        for (RegionData data : all) out.writeBytes(entry(data));
        Path tmp = folder.resolve("regions.tmp");
        Files.write(tmp, out.toByteArray());
        Moves.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
    }

    private static byte[] entry(RegionData data) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 15);
        out.writeBytes(new byte[ENTRY_HEAD]);
        data.write(new DataOutputStream(out));
        ByteBuffer entry = ByteBuffer.wrap(out.toByteArray());
        entry.putInt(0, entry.capacity() - ENTRY_HEAD).putInt(4, checksum(entry.slice(ENTRY_HEAD, entry.capacity() - ENTRY_HEAD)));
        return entry.array();
    }

    private static int checksum(ByteBuffer bytes) {
        CRC32C crc = new CRC32C();
        crc.update(bytes);
        return (int) crc.getValue();
    }

    private void clear() throws IOException {
        Files.createDirectories(folder);
        try (Stream<Path> old = Files.list(folder)) { for (Path p : (Iterable<Path>) old::iterator) if (Files.isRegularFile(p)) Files.deleteIfExists(p); }
        rewrite(Map.<Long, RegionData>of().values());
    }

    // ------------------------------------------------------------------ pictures

    /** Level 0 is 512 px for a region, level 1 is 128 px. */
    Path picture(int rx, int rz, int level) { return folder.resolve("r." + rx + "." + rz + "." + level + ".png"); }

    /** Writes next to the target and moves it in place, so a crash never leaves half a file. */
    void writePicture(int rx, int rz, int level, byte[] png) throws IOException {
        Path target = picture(rx, rz, level), tmp = target.resolveSibling(target.getFileName() + ".tmp" + Thread.currentThread().threadId());
        Files.write(tmp, png);
        Moves.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
    }
}
