package io.github.estebansa19.upkeep;

import io.github.estebansa19.upkeep.render.Png;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Random;

import static io.github.estebansa19.upkeep.Tests.check;
import static io.github.estebansa19.upkeep.Tests.failure;
import static io.github.estebansa19.upkeep.Tests.same;

/** Upkeep's own PNG code against Java's (tests may use the desktop module; the app doesn't). */
final class PngTest {
    static void javaReadsWhatUpkeepWrites() throws Exception {
        int[] argb = new int[37 * 21];
        Random random = new Random(4);
        for (int i = 0; i < argb.length; i++) argb[i] = random.nextInt(5) == 0 ? 0 : 0xFF000000 | random.nextInt(1 << 24);
        BufferedImage read = ImageIO.read(new ByteArrayInputStream(Png.encode(new Png.Image(37, 21, argb))));
        same(37, read.getWidth(), "width");
        check(Arrays.equals(argb, read.getRGB(0, 0, 37, 21, null, 0, 37)), "pixels");
    }

    static void upkeepReadsEveryKindJavaWrites() throws Exception {
        for (int type : new int[] { BufferedImage.TYPE_INT_ARGB, BufferedImage.TYPE_INT_RGB, BufferedImage.TYPE_BYTE_INDEXED, BufferedImage.TYPE_BYTE_BINARY,
            BufferedImage.TYPE_BYTE_GRAY, BufferedImage.TYPE_USHORT_GRAY }) {
            BufferedImage image = new BufferedImage(19, 13, type);
            Graphics2D g = image.createGraphics();
            g.setPaint(new java.awt.GradientPaint(0, 0, java.awt.Color.ORANGE, 19, 13, java.awt.Color.BLUE));
            g.fillOval(1, 1, 15, 11);
            g.dispose();
            ByteArrayOutputStream png = new ByteArrayOutputStream();
            ImageIO.write(image, "png", png);
            BufferedImage expected = ImageIO.read(new ByteArrayInputStream(png.toByteArray()));
            Png.Image actual = Png.decode(png.toByteArray());
            boolean gray = type == BufferedImage.TYPE_BYTE_GRAY || type == BufferedImage.TYPE_USHORT_GRAY;
            for (int i = 0; i < actual.argb().length; i++) {
                int x = i % 19, y = i / 19;
                // Java applies a gamma curve when it turns gray into RGB, so gray is compared with the stored value
                int want = gray ? 0xFF000000 | expected.getRaster().getSample(x, y, 0) >> (type == BufferedImage.TYPE_USHORT_GRAY ? 8 : 0) : expected.getRGB(x, y);
                if (gray) want |= (want & 255) << 16 | (want & 255) << 8;
                same(Integer.toHexString(want), Integer.toHexString(actual.argb()[i]), "type " + type + " pixel " + x + "," + y);
            }
        }
    }

    static void refusesOtherFiles() {
        check(failure(() -> Png.decode("GIF89a, not a PNG".getBytes())).contains("not a PNG"), "says so");
    }
}
