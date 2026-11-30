package com.commerceai.product;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.regex.Pattern;

/**
 * 商品与款式封面图片安全归一化与魔数校验工具。
 * <p>
 * 仅允许两类图片来源：
 * 1. 受限的内置演示静态资源路径（{@code /demo-assets/<flat-name>.jpg|jpeg|png|webp}，无目录穿越风险）；
 * 2. 解码后体积不超过 1 MB 的内联 {@code data:image/(jpeg|png|webp);base64,...} URI，
 *    并严格核对二进制文件头魔数（JPEG {@code FF D8 FF}、PNG 8 字节签名、WebP {@code RIFF....WEBP}）防止伪造 MIME。
 */
final class ProductCover {
    private static final int MAX_IMAGE_BYTES = 1024 * 1024;
    static final int MAX_URL_LENGTH = ((MAX_IMAGE_BYTES + 2) / 3) * 4 + 23;

    private static final Pattern DEMO_ASSET = Pattern.compile("/demo-assets/[a-zA-Z0-9_-]+\\.(?:jpg|jpeg|png|webp)");
    private static final Pattern DATA_IMAGE_PREFIX = Pattern.compile("^data:image/(jpeg|png|webp);base64,");
    private static final byte[] JPEG_HEADER = {(byte) 0xff, (byte) 0xd8, (byte) 0xff};
    private static final byte[] PNG_HEADER = {(byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a};
    private static final byte[] RIFF_HEADER = "RIFF".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] WEBP_HEADER = "WEBP".getBytes(StandardCharsets.US_ASCII);

    private ProductCover() {
    }

    static String normalize(String cover) {
        String value = cover == null ? "" : cover.strip();
        if (value.isEmpty() || DEMO_ASSET.matcher(value).matches()) {
            return value;
        }

        var prefix = DATA_IMAGE_PREFIX.matcher(value);
        if (prefix.find() && value.length() <= MAX_URL_LENGTH) {
            try {
                byte[] image = Base64.getDecoder().decode(value.substring(prefix.end()));
                if (image.length <= MAX_IMAGE_BYTES && hasImageSignature(prefix.group(1), image)) {
                    return value;
                }
            } catch (IllegalArgumentException ignored) {
                // Invalid Base64 is reported as an invalid cover below.
            }
        }

        throw new InvalidCoverException();
    }

    static final class InvalidCoverException extends ResponseStatusException {
        InvalidCoverException() {
            super(HttpStatus.BAD_REQUEST, "封面须为 1 MB 以内的 JPG、PNG 或 WebP 图片");
        }
    }

    private static boolean hasImageSignature(String format, byte[] image) {
        return switch (format) {
            case "jpeg" -> startsWith(image, JPEG_HEADER, 0);
            case "png" -> startsWith(image, PNG_HEADER, 0);
            case "webp" -> startsWith(image, RIFF_HEADER, 0) && startsWith(image, WEBP_HEADER, 8);
            default -> false;
        };
    }

    private static boolean startsWith(byte[] image, byte[] header, int offset) {
        return image.length >= offset + header.length
                && Arrays.equals(image, offset, offset + header.length, header, 0, header.length);
    }
}
