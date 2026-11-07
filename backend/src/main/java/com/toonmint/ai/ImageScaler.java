package com.toonmint.ai;

import java.awt.image.BufferedImage;

/**
 * Redimensionare pur Java, fără {@code Graphics2D}.
 *
 * <p>Pipeline-ul rulează și ca binar GraalVM native image, unde inițializarea
 * {@code sun.java2d.SurfaceData} eșuează: orice {@code createGraphics()} /
 * {@code drawImage()} aruncă {@code NoClassDefFoundError}, deci jobul rămâne fără
 * imagine. Un filtru de tip „box” peste rasterul citit cu {@code getRGB} nu atinge
 * deloc conducta de desenare a lui AWT și dă rezultate deterministe pe ambele
 * runtime-uri.
 */
public final class ImageScaler {

    private ImageScaler() {
    }

    /**
     * Micșorează imaginea păstrând proporțiile, dacă latura maximă depășește limita.
     * O imagine deja suficient de mică este întoarsă neatinsă.
     */
    public static BufferedImage downscale(BufferedImage source, int maxDimension) {
        if (source == null || maxDimension <= 0) {
            return source;
        }
        int width = source.getWidth();
        int height = source.getHeight();
        int longest = Math.max(width, height);
        if (longest <= maxDimension) {
            return source;
        }
        double scale = (double) maxDimension / longest;
        int targetWidth = Math.max(1, (int) Math.round(width * scale));
        int targetHeight = Math.max(1, (int) Math.round(height * scale));
        return resample(source, targetWidth, targetHeight);
    }

    /**
     * Media ariei sursă pentru fiecare pixel destinație, canal cu canal.
     *
     * <p>Se citește câte un rând din sursă, ca memoria necesară să nu depindă de
     * dimensiunea fotografiei încărcate.
     */
    static BufferedImage resample(BufferedImage source, int targetWidth, int targetHeight) {
        int sourceWidth = source.getWidth();
        int sourceHeight = source.getHeight();
        BufferedImage output = new BufferedImage(targetWidth, targetHeight, BufferedImage.TYPE_INT_RGB);

        int[] columnStart = new int[targetWidth + 1];
        for (int x = 0; x <= targetWidth; x++) {
            columnStart[x] = (int) ((long) x * sourceWidth / targetWidth);
        }
        int[] row = new int[sourceWidth];

        for (int y = 0; y < targetHeight; y++) {
            int sourceYStart = (int) ((long) y * sourceHeight / targetHeight);
            int sourceYEnd = Math.max(sourceYStart + 1, (int) ((long) (y + 1) * sourceHeight / targetHeight));

            long[] sum = new long[targetWidth * 3];
            for (int sourceY = sourceYStart; sourceY < sourceYEnd; sourceY++) {
                source.getRGB(0, sourceY, sourceWidth, 1, row, 0, sourceWidth);
                for (int x = 0; x < targetWidth; x++) {
                    int from = columnStart[x];
                    int to = Math.max(from + 1, columnStart[x + 1]);
                    for (int sourceX = from; sourceX < to; sourceX++) {
                        int rgb = row[sourceX];
                        sum[x * 3] += (rgb >> 16) & 0xFF;
                        sum[x * 3 + 1] += (rgb >> 8) & 0xFF;
                        sum[x * 3 + 2] += rgb & 0xFF;
                    }
                }
            }

            int samples = (sourceYEnd - sourceYStart);
            for (int x = 0; x < targetWidth; x++) {
                int from = columnStart[x];
                int to = Math.max(from + 1, columnStart[x + 1]);
                long count = (long) samples * (to - from);
                int red = (int) (sum[x * 3] / count);
                int green = (int) (sum[x * 3 + 1] / count);
                int blue = (int) (sum[x * 3 + 2] / count);
                output.setRGB(x, y, (red << 16) | (green << 8) | blue);
            }
        }
        return output;
    }
}
