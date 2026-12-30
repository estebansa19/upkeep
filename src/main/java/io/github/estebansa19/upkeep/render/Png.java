package io.github.estebansa19.upkeep.render;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

/** Reads and writes PNG images. Doing this here keeps Java's desktop module out of the app. */
public final class Png {
    private Png() {}

    private static final byte[] SIGNATURE = { (byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10 };
    private static final int GRAY = 0, RGB = 2, PALETTE = 3, GRAY_ALPHA = 4, RGBA = 6;

    /** Pixels as 0xAARRGGBB, row by row. */
    public record Image(int width, int height, int[] argb) {}

    // ------------------------------------------------------------------ writing

    /** Fast compression: map tiles are cached on disk and only travel to this computer's browser. */
    public static byte[] encode(Image image) {
        int w = image.width(), h = image.height();
        byte[] rows = new byte[h * (w * 4 + 1)];
        int at = 0;
        for (int y = 0; y < h; y++) {
            rows[at++] = 1; // the "Sub" filter: each byte minus the one a pixel to the left
            int left = 0;
            for (int x = 0; x < w; x++) {
                int p = image.argb()[y * w + x];
                rows[at++] = (byte) ((p >> 16) - (left >> 16));
                rows[at++] = (byte) ((p >> 8) - (left >> 8));
                rows[at++] = (byte) (p - left);
                rows[at++] = (byte) ((p >>> 24) - (left >>> 24));
                left = p;
            }
        }
        try {
            ByteArrayOutputStream packed = new ByteArrayOutputStream(rows.length / 3);
            Deflater deflater = new Deflater(Deflater.BEST_SPEED);
            try (DeflaterOutputStream z = new DeflaterOutputStream(packed, deflater, 1 << 16)) { z.write(rows); } finally { deflater.end(); }
            ByteArrayOutputStream out = new ByteArrayOutputStream(packed.size() + 64);
            out.writeBytes(SIGNATURE);
            ByteArrayOutputStream header = new ByteArrayOutputStream();
            DataOutputStream d = new DataOutputStream(header);
            d.writeInt(w);
            d.writeInt(h);
            d.write(new byte[] { 8, RGBA, 0, 0, 0 });
            section(out, "IHDR", header.toByteArray());
            section(out, "IDAT", packed.toByteArray());
            section(out, "IEND", new byte[0]);
            return out.toByteArray();
        } catch (IOException e) {
            throw new AssertionError("writing to memory cannot fail", e);
        }
    }

    private static void section(ByteArrayOutputStream out, String type, byte[] content) throws IOException {
        DataOutputStream d = new DataOutputStream(out);
        CRC32 crc = new CRC32();
        byte[] name = type.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        crc.update(name);
        crc.update(content);
        d.writeInt(content.length);
        d.write(name);
        d.write(content);
        d.writeInt((int) crc.getValue());
    }

    // ------------------------------------------------------------------ reading

    /** Reads any PNG Minecraft ships: every color type, 1 to 16 bits, not interlaced. */
    public static Image decode(byte[] png) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(png));
        if (!java.util.Arrays.equals(in.readNBytes(8), SIGNATURE)) throw new IOException("not a PNG file");
        int w = 0, h = 0, bits = 0, type = 0;
        byte[] palette = new byte[0], transparency = new byte[0];
        ByteArrayOutputStream packed = new ByteArrayOutputStream();
        for (boolean more = true; more; ) {
            int length = in.readInt();
            String name = new String(in.readNBytes(4), java.nio.charset.StandardCharsets.US_ASCII);
            byte[] content = in.readNBytes(length);
            in.readInt(); // checksum: a damaged image fails to inflate anyway
            switch (name) {
                case "IHDR" -> {
                    DataInputStream d = new DataInputStream(new ByteArrayInputStream(content));
                    w = d.readInt();
                    h = d.readInt();
                    bits = d.readUnsignedByte();
                    type = d.readUnsignedByte();
                    if (content[12] != 0) throw new IOException("interlaced PNG files are not supported");
                }
                case "PLTE" -> palette = content;
                case "tRNS" -> transparency = content;
                case "IDAT" -> packed.writeBytes(content);
                case "IEND" -> more = false;
                default -> { }
            }
        }
        int channels = switch (type) { case RGB -> 3; case GRAY_ALPHA -> 2; case RGBA -> 4; default -> 1; };
        int rowBytes = (w * channels * bits + 7) / 8, pixelBytes = Math.max(1, channels * bits / 8);
        byte[] row = new byte[rowBytes], above = new byte[rowBytes];
        int[] argb = new int[w * h];
        try (InflaterInputStream rows = new InflaterInputStream(new ByteArrayInputStream(packed.toByteArray()))) {
            for (int y = 0; y < h; y++) {
                int filter = rows.read();
                if (rows.readNBytes(row, 0, rowBytes) < rowBytes) throw new IOException("truncated PNG");
                unfilter(filter, row, above, pixelBytes);
                for (int x = 0; x < w; x++) argb[y * w + x] = pixel(row, x, bits, type, channels, palette, transparency);
                byte[] swap = above;
                above = row;
                row = swap;
            }
        }
        return new Image(w, h, argb);
    }

    private static void unfilter(int filter, byte[] row, byte[] above, int pixelBytes) throws IOException {
        for (int i = 0; i < row.length; i++) {
            int left = i >= pixelBytes ? row[i - pixelBytes] & 255 : 0, up = above[i] & 255, corner = i >= pixelBytes ? above[i - pixelBytes] & 255 : 0;
            row[i] += (byte) switch (filter) {
                case 0 -> 0;
                case 1 -> left;
                case 2 -> up;
                case 3 -> (left + up) / 2;
                case 4 -> paeth(left, up, corner);
                default -> throw new IOException("unknown PNG filter " + filter);
            };
        }
    }

    private static int paeth(int left, int up, int corner) {
        int guess = left + up - corner, dl = Math.abs(guess - left), du = Math.abs(guess - up), dc = Math.abs(guess - corner);
        return dl <= du && dl <= dc ? left : du <= dc ? up : corner;
    }

    private static int pixel(byte[] row, int x, int bits, int type, int channels, byte[] palette, byte[] transparency) {
        if (type == PALETTE) {
            int i = sample(row, x, bits);
            int alpha = i < transparency.length ? transparency[i] & 255 : 255;
            return alpha << 24 | (palette[i * 3] & 255) << 16 | (palette[i * 3 + 1] & 255) << 8 | palette[i * 3 + 2] & 255;
        }
        int max = (1 << Math.min(bits, 8)) - 1, at = x * channels;
        int first = sample(row, at, bits) * 255 / max;
        if (type == GRAY || type == GRAY_ALPHA) {
            boolean clear = type == GRAY && transparency.length >= 2 && sample(row, at, bits) == (transparency[1] & 255);
            int alpha = type == GRAY_ALPHA ? sample(row, at + 1, bits) : clear ? 0 : 255;
            return alpha << 24 | first << 16 | first << 8 | first;
        }
        int alpha = type == RGBA ? sample(row, at + 3, bits) : 255;
        return alpha << 24 | first << 16 | sample(row, at + 1, bits) << 8 | sample(row, at + 2, bits);
    }

    /** Sample i of a row; 16-bit samples are cut to their high byte. */
    private static int sample(byte[] row, int i, int bits) {
        if (bits == 8) return row[i] & 255;
        if (bits == 16) return row[i * 2] & 255;
        int bit = i * bits;
        return (row[bit >> 3] & 255) >> (8 - bits - (bit & 7)) & (1 << bits) - 1;
    }
}
