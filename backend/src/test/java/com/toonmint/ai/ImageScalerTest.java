package com.toonmint.ai;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class ImageScalerTest {

    @Test
    void keepsAspectRatioAndColours() {
        BufferedImage source = new BufferedImage(1400, 700, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < source.getHeight(); y++) {
            for (int x = 0; x < source.getWidth(); x++) {
                // Jumătatea stângă roșie, jumătatea dreaptă albastră.
                source.setRGB(x, y, x < source.getWidth() / 2 ? 0xFF0000 : 0x0000FF);
            }
        }

        BufferedImage scaled = ImageScaler.downscale(source, 1024);

        assertEquals(1024, scaled.getWidth());
        assertEquals(512, scaled.getHeight());
        assertEquals(0xFF0000, scaled.getRGB(10, 10) & 0xFFFFFF, "left side stays red");
        assertEquals(0x0000FF, scaled.getRGB(1010, 500) & 0xFFFFFF, "right side stays blue");
    }

    @Test
    void returnsTheSameImageWhenItAlreadyFits() {
        BufferedImage source = new BufferedImage(640, 480, BufferedImage.TYPE_INT_RGB);

        assertSame(source, ImageScaler.downscale(source, 1024));
        assertSame(source, ImageScaler.downscale(source, 0));
    }

    @Test
    void averagesPixelsInsteadOfDroppingRows() {
        BufferedImage source = new BufferedImage(4, 2, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 2; y++) {
            source.setRGB(0, y, 0xFFFFFF);
            source.setRGB(1, y, 0x000000);
            source.setRGB(2, y, 0xFFFFFF);
            source.setRGB(3, y, 0x000000);
        }

        BufferedImage scaled = ImageScaler.downscale(source, 2);

        assertEquals(2, scaled.getWidth());
        assertEquals(1, scaled.getHeight());
        // Fiecare pixel destinație este media unei perechi alb + negru.
        assertEquals(0x7F7F7F, scaled.getRGB(0, 0) & 0xFFFFFF);
        assertEquals(0x7F7F7F, scaled.getRGB(1, 0) & 0xFFFFFF);
    }
}
