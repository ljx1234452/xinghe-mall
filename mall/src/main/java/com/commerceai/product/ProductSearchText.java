package com.commerceai.product;

/**
 * 商品与店铺检索文本归一化工具：
 * 负责裁剪首尾空白（含全角/BOM 空白字符），并将查询词构造为仅折叠 ASCII 字母大小写、
 * 对所有正则元字符精确转义的 MySQL {@code REGEXP_LIKE(..., 'c')} 字面量模式。
 */
final class ProductSearchText {
    static final int MAX_QUERY_CODE_POINTS = 80;

    private ProductSearchText() {}

    static String trimQuery(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        int start = 0;
        int end = raw.length();
        while (start < end && isQuerySpace(raw.charAt(start))) start++;
        while (start < end && isQuerySpace(raw.charAt(end - 1))) end--;
        return raw.substring(start, end);
    }

    private static boolean isQuerySpace(char value) {
        return Character.isSpaceChar(value) || value == '\ufeff' || (value >= '\t' && value <= '\r');
    }

    // The case-sensitive MySQL match folds only ASCII letters by construction. User punctuation stays literal.
    static String asciiInsensitiveLiteral(String query) {
        StringBuilder result = new StringBuilder();
        query.codePoints().forEach(letter -> {
            if ((letter >= 'A' && letter <= 'Z') || (letter >= 'a' && letter <= 'z')) {
                char ascii = (char) letter;
                result.append('[').append(Character.toUpperCase(ascii)).append(Character.toLowerCase(ascii)).append(']');
            } else {
                if ("\\^$.|?*+()[]{}".indexOf(letter) >= 0) result.append('\\');
                result.appendCodePoint(letter);
            }
        });
        return result.toString();
    }
}
