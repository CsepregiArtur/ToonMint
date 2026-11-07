package com.toonmint.ai;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

@Component
public class ImageOptimizer {

    private static final Logger log = LoggerFactory.getLogger(ImageOptimizer.class);

    /**
     * Redimensionează rezultatul dacă depășește dimensiunea maximă configurată.
     */
    public GeneratedImage downscaleIfNeeded(GeneratedImage image, int maxDimension) {
        try {
            BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(image.data()));
            if (decoded == null) {
                return image;
            }
            if (decoded.getWidth() <= maxDimension && decoded.getHeight() <= maxDimension) {
                return image;
            }
            BufferedImage scaled = ImageScaler.downscale(decoded, maxDimension);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            ImageIO.write(scaled, "png", output);
            return new GeneratedImage(output.toByteArray(), "image/png");
        } catch (IOException | IllegalArgumentException ex) {
            log.warn("Could not downscale generated image, returning original: {}", ex.getMessage());
            return image;
        }
    }
}
