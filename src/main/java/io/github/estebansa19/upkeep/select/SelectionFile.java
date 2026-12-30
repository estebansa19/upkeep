package io.github.estebansa19.upkeep.select;

import java.io.IOException;
import java.util.TreeMap;

/**
 * Selections as text, in MCA Selector's format: "rx;rz" is a whole region, "rx;rz;cx;cz" one chunk, and a first line
 * "inverted" means everything except what is listed.
 */
public final class SelectionFile {
    private SelectionFile() {}

    /** Every chunk that exists; only asked for when a file is inverted. */
    @FunctionalInterface
    public interface Existing { ChunkSet get() throws IOException; }

    public static ChunkSet parse(String text, Existing existing) throws IOException {
        ChunkSet listed = new ChunkSet();
        boolean inverted = false;
        int number = 0;
        for (String raw : text.split("\\R")) {
            String line = raw.trim();
            number++;
            if (line.isEmpty() || line.startsWith("#")) continue;
            if (line.equals("inverted")) { inverted = true; continue; }
            String[] parts = line.split(";");
            try {
                if (parts.length == 2) addRegion(listed, Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim()));
                else if (parts.length == 4) listed.add(Integer.parseInt(parts[2].trim()), Integer.parseInt(parts[3].trim()));
                else throw new IOException("This isn't a selection file: line " + number + " should look like 0;0 or 0;0;12;7");
            } catch (NumberFormatException e) {
                throw new IOException("This isn't a selection file: line " + number + " has something that isn't a number");
            }
        }
        return inverted ? existing.get().copy().removeAll(listed) : listed;
    }

    private static void addRegion(ChunkSet set, int rx, int rz) {
        byte[] full = new byte[128];
        java.util.Arrays.fill(full, (byte) -1);
        set.setRegion(rx, rz, full);
    }

    public static String format(ChunkSet chunks) {
        StringBuilder out = new StringBuilder();
        new TreeMap<>(chunks.toBytes()).forEach((key, mask) -> {
            int rx = ChunkSet.keyX(key), rz = ChunkSet.keyZ(key);
            String region = rx + ";" + rz;
            boolean whole = true;
            for (byte b : mask) whole &= b == -1;
            if (whole) { out.append(region).append('\n'); return; }
            for (int i = 0; i < 1024; i++)
                if ((mask[i >> 3] >> (i & 7) & 1) != 0) out.append(region).append(';').append(rx * 32 + (i & 31)).append(';').append(rz * 32 + (i >> 5)).append('\n');
        });
        return out.toString();
    }
}
