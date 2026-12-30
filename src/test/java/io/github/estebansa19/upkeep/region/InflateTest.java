package io.github.estebansa19.upkeep.region;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Random;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

import static io.github.estebansa19.upkeep.Tests.check;
import static io.github.estebansa19.upkeep.Tests.same;

/** Upkeep's own unpacking against Java's. */
public final class InflateTest {
    private static byte[] packed(byte[] data, int level, int strategy) {
        Deflater deflater = new Deflater(level);
        deflater.setStrategy(strategy);
        deflater.setInput(data);
        deflater.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[1 << 16];
        while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer));
        deflater.end();
        return out.toByteArray();
    }

    /** From noise to long repetitions, with matches of every length and distance. */
    private static byte[] data(Random random) {
        byte[] data = new byte[switch (random.nextInt(4)) { case 0 -> random.nextInt(20); case 1 -> random.nextInt(3000); case 2 -> random.nextInt(70_000); default -> random.nextInt(400_000); }];
        int kinds = 1 << random.nextInt(9);
        for (int i = 0; i < data.length; ) {
            int run = Math.min(data.length - i, 1 + random.nextInt(random.nextBoolean() ? 10 : 600)), back = 1 + random.nextInt(1 << 1 + random.nextInt(15));
            if (random.nextInt(3) == 0 || back > i) for (int end = i + Math.min(run, 40); i < end; i++) data[i] = (byte) (random.nextInt(kinds) * 37);
            else for (int end = i + run; i < end; i++) data[i] = data[i - back];
        }
        return data;
    }

    static void unpacksLikeJava() {
        Random random = new Random(7);
        Inflate inflate = new Inflate();
        int[] strategies = { Deflater.DEFAULT_STRATEGY, Deflater.FILTERED, Deflater.HUFFMAN_ONLY };
        for (int i = 0; i < 1500; i++) {
            byte[] data = data(random), packed = packed(data, random.nextInt(10), strategies[random.nextInt(3)]);
            same(data.length, inflate.unpack(packed), "length of number " + i);
            check(Arrays.equals(data, Arrays.copyOf(inflate.out, data.length)), "content of number " + i);
        }
    }

    static void neverAcceptsWhatJavaRefuses() {
        Random random = new Random(8);
        Inflate inflate = new Inflate();
        int refused = 0;
        for (int i = 0; i < 6000; i++) {
            byte[] packed = packed(Arrays.copyOf(data(random), 3000), 1 + random.nextInt(9), Deflater.DEFAULT_STRATEGY);
            if (random.nextBoolean()) packed = Arrays.copyOf(packed, random.nextInt(packed.length));
            else for (int n = 1 + random.nextInt(3); n > 0; n--) packed[random.nextInt(packed.length)] ^= (byte) (1 << random.nextInt(8));
            int length = inflate.unpack(packed);
            if (length < 0) { refused++; continue; } // then Java decides
            byte[] expected = new byte[length + 1];
            Inflater java = new Inflater();
            java.setInput(packed);
            try {
                same(length, java.inflate(expected), "length of number " + i);
                check(java.finished() && Arrays.equals(expected, 0, length, inflate.out, 0, length), "content of number " + i);
            } catch (DataFormatException e) {
                throw new AssertionError("Java refuses number " + i, e);
            } finally {
                java.end();
            }
        }
        check(refused > 5000, "damaged data is noticed: " + refused);
    }

    static void survivesNoise() {
        Random random = new Random(9);
        Inflate inflate = new Inflate();
        byte[] noise = new byte[4000];
        for (int i = 0; i < 20_000; i++) {
            random.nextBytes(noise);
            noise[0] = 0x78;
            noise[1] = 1;
            inflate.unpack(noise);
        }
    }
}
