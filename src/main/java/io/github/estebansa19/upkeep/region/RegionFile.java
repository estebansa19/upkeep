package io.github.estebansa19.upkeep.region;

import io.github.estebansa19.upkeep.nbt.Nbt;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/** Read-only access to one Anvil region file (r.X.Z.mca): 32x32 chunks, 4 KiB sectors. */
public final class RegionFile implements Closeable {
    public static final int SECTOR = 4096;
    public static final int GZIP = 1, ZLIB = 2, NONE = 3, LZ4 = 4, CUSTOM = 127, EXTERNAL_FLAG = 128;

    private final Path path;
    private final int rx, rz;
    private final RandomAccessFile file;
    private final long fileLength;
    private final int[] locations = new int[1024];
    private final int[] timestamps = new int[1024];

    private RegionFile(Path path, int rx, int rz) throws IOException {
        this.path = path;
        this.rx = rx;
        this.rz = rz;
        if (Files.size(path) < 2 * SECTOR) { file = null; fileLength = 0; return; } // empty or truncated: no chunks
        file = new RandomAccessFile(path.toFile(), "r");
        fileLength = file.length();
        byte[] header = new byte[2 * SECTOR];
        file.readFully(header);
        ByteBuffer.wrap(header).asIntBuffer().get(locations).get(timestamps);
    }

    /** Opens r.X.Z.mca; the coordinates come from the file name. */
    public static RegionFile open(Path path) throws IOException {
        int[] c = coords(path.getFileName().toString());
        if (c == null) throw new IOException("not a region file name: " + path);
        return new RegionFile(path, c[0], c[1]);
    }

    /** {rx, rz} from "r.X.Z.mca", or null. */
    public static int[] coords(String name) {
        String[] p = name.split("\\.");
        if (p.length != 4 || !p[0].equals("r") || !p[3].equals("mca")) return null;
        try { return new int[] { Integer.parseInt(p[1]), Integer.parseInt(p[2]) }; } catch (NumberFormatException e) { return null; }
    }

    /** The region files in a folder; none when the folder doesn't exist. */
    public static List<Path> list(Path folder) throws IOException {
        if (!Files.isDirectory(folder)) return List.of();
        try (var files = Files.list(folder)) { return files.filter(f -> coords(f.getFileName().toString()) != null).sorted().toList(); }
    }

    public int rx() { return rx; }
    public int rz() { return rz; }
    public int cx(int idx) { return rx * 32 + (idx & 31); }
    public int cz(int idx) { return rz * 32 + (idx >> 5); }

    public boolean has(int idx) { return file != null && (locations[idx] >>> 8) >= 2 && (locations[idx] & 0xff) > 0; }

    public int timestamp(int idx) { return timestamps[idx]; }

    /** Disk space the chunk takes (its sectors; an oversized chunk's external file is not counted). */
    public int kilobytes(int idx) { return (locations[idx] & 0xff) * (SECTOR / 1024); }

    public int chunkCount() { int n = 0; for (int i = 0; i < 1024; i++) if (has(i)) n++; return n; }

    /** The chunk exactly as stored (compressed), or null when absent. Throws on a corrupt entry. */
    public synchronized RawChunk raw(int idx) throws IOException {
        if (!has(idx)) return null;
        long off = (long) (locations[idx] >>> 8) * SECTOR;
        int sectors = locations[idx] & 0xff;
        if (off + 5 > fileLength) throw new IOException("chunk " + idx + " points past the end of " + path.getFileName());
        ByteBuffer stored = ByteBuffer.wrap(new byte[(int) Math.min(sectors * SECTOR, fileLength - off)]);
        file.seek(off);
        file.readFully(stored.array());
        int len = stored.getInt(), comp = stored.get() & 0xff;
        int cx = cx(idx), cz = cz(idx);
        if ((comp & EXTERNAL_FLAG) != 0) {
            Path ext = externalFile(idx);
            if (!Files.exists(ext)) throw new IOException("missing external chunk file " + ext.getFileName());
            return new RawChunk(comp & 0x7f, Files.readAllBytes(ext), true);
        }
        if (!fits(idx, len))
            throw new IOException("bad length " + len + " for chunk " + cx + "," + cz + " in " + path.getFileName());
        return new RawChunk(comp, Arrays.copyOfRange(stored.array(), 5, 4 + len), false);
    }

    /** A whole region file in memory with some chunks of another one, exactly as they are stored there. */
    public record Packed(ByteBuffer file, BitSet chunks, boolean external) {}

    /**
     * Collects {@code wanted} into a new region file, reading what lies next to each other at once. Chunks whose entry is damaged
     * are left out. {@code memory} is used again if it is large enough.
     */
    public Packed pack(BitSet wanted, ByteBuffer memory) throws IOException {
        BitSet chunks = (BitSet) wanted.clone();
        chunks.stream().filter(i -> !has(i) || (long) (locations[i] >>> 8) * SECTOR + 5 > fileLength).forEach(chunks::clear);
        while (true) {
            int[] order = chunks.stream().boxed().sorted(Comparator.comparingInt(i -> locations[i] >>> 8)).mapToInt(i -> i).toArray();
            int size = 2 * SECTOR;
            for (int i : order) size += (locations[i] & 0xff) * SECTOR;
            ByteBuffer out = memory != null && memory.capacity() >= size ? memory.clear().limit(size) : ByteBuffer.allocateDirect(size);
            memory = out;
            for (int i = 0; i < 2 * SECTOR; i += 8) out.putLong(i, 0);
            BitSet damaged = new BitSet();
            boolean external = false;
            for (int from = 0, to, at = 2 * SECTOR; from < order.length; from = to) {
                int next = locations[order[from]] >>> 8, start = at;
                for (to = from; to < order.length && locations[order[to]] >>> 8 == next; to++) {
                    int sectors = locations[order[to]] & 0xff;
                    out.putInt(order[to] * 4, at / SECTOR << 8 | sectors).putInt(SECTOR + order[to] * 4, timestamps[order[to]]);
                    next += sectors;
                    at += sectors * SECTOR;
                }
                readSectors(out.slice(start, at - start), (long) (locations[order[from]] >>> 8) * SECTOR);
            }
            for (int i : order) {
                int at = (out.getInt(i * 4) >>> 8) * SECTOR, length = out.getInt(at);
                boolean outside = (out.get(at + 4) & EXTERNAL_FLAG) != 0;
                external |= outside;
                if (outside ? !Files.exists(externalFile(i)) : !fits(i, length)) damaged.set(i);
            }
            if (damaged.isEmpty()) return new Packed(out.rewind(), chunks, external);
            chunks.andNot(damaged);
        }
    }

    /** Fills {@code out} from the file; what is past its end is zero. */
    private void readSectors(ByteBuffer out, long from) throws IOException {
        while (out.hasRemaining()) {
            int n = file.getChannel().read(out, from);
            if (n < 0) break;
            from += n;
        }
        while (out.hasRemaining()) out.put((byte) 0);
    }

    private boolean fits(int idx, int length) {
        return length >= 1 && length <= (locations[idx] & 0xff) * SECTOR - 4 && (long) (locations[idx] >>> 8) * SECTOR + 4 + length <= fileLength;
    }

    /** Whether the chunk has a file of its own. */
    public synchronized boolean isExternal(int idx) throws IOException {
        file.seek((long) (locations[idx] >>> 8) * SECTOR + 4);
        return (file.read() & EXTERNAL_FLAG) != 0;
    }

    /** Where a chunk that is too large for the region file is. */
    public Path externalFile(int idx) { return path.resolveSibling("c." + cx(idx) + "." + cz(idx) + ".mcc"); }

    public Map<String, Object> nbt(int idx) throws IOException {
        RawChunk r = raw(idx);
        return r == null ? null : Nbt.read(decompress(r));
    }

    public static byte[] decompress(RawChunk r) throws IOException {
        switch (r.compression()) {
            case GZIP: try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(r.data()))) { return in.readAllBytes(); }
            case ZLIB: try (InputStream in = new InflaterInputStream(new ByteArrayInputStream(r.data()))) { return in.readAllBytes(); }
            case NONE: return r.data();
            case LZ4: return Lz4.decodeBlockStream(r.data());
            default: throw new IOException("unsupported chunk compression " + r.compression());
        }
    }

    /** Unpacks one chunk after the other into the same memory. For one thread. */
    public static final class Unpacker {
        private final Inflate inflate = new Inflate();

        /** The chunk without the tags called one of {@code skipped}. */
        public Map<String, Object> nbt(RawChunk raw, Set<String> skipped) throws IOException {
            int length = raw.compression() == ZLIB ? inflate.unpack(raw.data()) : -1;
            if (length >= 0) return Nbt.read(inflate.out, length, skipped);
            byte[] data = decompress(raw); // says what is wrong if something is
            return Nbt.read(data, data.length, skipped);
        }
    }

    public static RawChunk compress(Map<String, Object> chunk) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DeflaterOutputStream z = new DeflaterOutputStream(out)) { z.write(Nbt.write(chunk)); }
        return new RawChunk(ZLIB, out.toByteArray(), false);
    }

    @Override
    public void close() throws IOException { if (file != null) file.close(); }

    /** A chunk as stored: compression type (without the external flag) and the compressed bytes. */
    public record RawChunk(int compression, byte[] data, boolean external) {}
}
