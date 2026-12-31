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

/**
 * 商家后台商品列表封面 PNG 缩略图安全生成器（最大边长 160px）。
 * <p>
 * 防御图像解压炸弹（Decompression Bomb）的多重边界：
 * 1. 源字节流上限 1 MB，并在读取完整像素前先通过 {@link ImageReader} 探查宽高，限制单边不超过 12,000px、总像素不超过 3,600 万；
 * 2. 超大图解码时先按目标尺寸 2 倍设置 {@code sourceSubsampling} 降采样读取，大幅降低堆内存峰值，再用双线性插值缩放到 160px 以内；
 * 3. 兼容 JPG/PNG/WebP（含 classpath 下 {@code /demo-assets/} 与 Base64 Data URI），统一输出 PNG 字节流。
 */
final class MerchantProductThumbnail {
    private static final int SOURCE_BYTES = 1024 * 1024;
    private static final long SOURCE_PIXELS = 36_000_000;
    private static final int SOURCE_EDGE = 12_000;
    static final int MERCHANT_EDGE = 160;
    static final int PUBLIC_COVER_EDGE = 320;

    private MerchantProductThumbnail() {}

    static String normalizedCover(String rawCover) {
        try {
            return ProductCover.normalize(rawCover);
        } catch (ResponseStatusException invalidLegacyCover) {
            return "";
        }
    }

    static Optional<byte[]> png(String rawCover) {
        return png(rawCover, MERCHANT_EDGE);
    }

    static Optional<byte[]> png(String rawCover, int maxEdge) {
        if (maxEdge < 1) throw new IllegalArgumentException("maxEdge must be positive");
        String cover = normalizedCover(rawCover);
        if (cover.isEmpty()) return Optional.empty();
        try {
            byte[] data = coverBytes(cover);
            if (data.length > SOURCE_BYTES) return Optional.empty();
            BufferedImage image = decode(data, maxEdge);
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

    private static BufferedImage decode(byte[] data, int maxEdge) throws IOException {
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
                int sample = Math.max(1, edge / (maxEdge * 2));
                parameters.setSourceSubsampling(sample, sample, 0, 0);
                BufferedImage source = reader.read(0, parameters);
                if (edge <= maxEdge) return source;

                double scale = (double) maxEdge / edge;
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
