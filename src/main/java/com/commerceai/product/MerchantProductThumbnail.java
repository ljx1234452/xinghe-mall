package com.commerceai.product;

import org.springframework.core.io.ClassPathResource;
import org.springframework.web.server.ResponseStatusException;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.Optional;

final class MerchantProductThumbnail {
    private static final int SOURCE_BYTES = 1024 * 1024;
    private static final long SOURCE_PIXELS = 36_000_000;
    private static final int SOURCE_EDGE = 12_000;
    private static final int THUMBNAIL_EDGE = 160;

    private MerchantProductThumbnail() {}

    static String normalizedCover(String rawCover) {
        try {
            return ProductCover.normalize(rawCover);
        } catch (ResponseStatusException invalidLegacyCover) {
            return "";
        }
    }

    static Optional<byte[]> png(String rawCover) {
        String cover = normalizedCover(rawCover);
        if (cover.isEmpty()) return Optional.empty();
        try {
            byte[] data = coverBytes(cover);
            if (data.length > SOURCE_BYTES) return Optional.empty();
            BufferedImage image = decode(data);
            if (image == null) return Optional.empty();

            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (var output = new MemoryCacheImageOutputStream(bytes)) {
                if (!ImageIO.write(image, "png", output)) return Optional.empty();
            }
            return Optional.of(bytes.toByteArray());
        } catch (IOException | IllegalArgumentException | IndexOutOfBoundsException | NegativeArraySizeException malformedCover) {
            return Optional.empty();
        }
    }

    private static byte[] coverBytes(String cover) throws IOException {
        if (cover.startsWith("data:")) {
            return Base64.getDecoder().decode(cover.substring(cover.indexOf(',') + 1));
        }
        // ProductCover restricts local covers to flat filenames in /demo-assets.
        try (var stream = new ClassPathResource("static" + cover).getInputStream()) {
            return stream.readNBytes(SOURCE_BYTES + 1);
        }
    }

    private static BufferedImage decode(byte[] data) throws IOException {
        try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(data))) {
            var readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) return null;
            ImageReader reader = readers.next();
            try {
                reader.setInput(stream, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                int edge = Math.max(width, height);
                if (width < 1 || height < 1 || edge > SOURCE_EDGE || (long) width * height > SOURCE_PIXELS) {
                    return null;
                }

                var parameters = reader.getDefaultReadParam();
                int sample = Math.max(1, edge / (THUMBNAIL_EDGE * 2));
                parameters.setSourceSubsampling(sample, sample, 0, 0);
                BufferedImage source = reader.read(0, parameters);
                if (edge <= THUMBNAIL_EDGE) return source;

                double scale = (double) THUMBNAIL_EDGE / edge;
                int targetWidth = Math.max(1, (int) Math.round(scale * width));
                int targetHeight = Math.max(1, (int) Math.round(scale * height));
                BufferedImage scaled = new BufferedImage(targetWidth, targetHeight, BufferedImage.TYPE_INT_ARGB);
                var graphics = scaled.createGraphics();
                try {
                    graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    graphics.drawImage(source, 0, 0, targetWidth, targetHeight, null);
                } finally {
                    graphics.dispose();
                }
                return scaled;
            } finally {
                reader.dispose();
            }
        }
    }
}
