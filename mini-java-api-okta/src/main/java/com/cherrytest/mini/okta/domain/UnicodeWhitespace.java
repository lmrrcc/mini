package com.cherrytest.mini.okta.domain;

import java.util.ArrayList;
import java.util.List;

public final class UnicodeWhitespace {
    private UnicodeWhitespace() {}

    public static boolean isWhitespace(int codePoint) {
        return (codePoint >= 0x09 && codePoint <= 0x0D)
                || codePoint == 0x20
                || codePoint == 0x85
                || codePoint == 0xA0
                || codePoint == 0x1680
                || (codePoint >= 0x2000 && codePoint <= 0x200A)
                || codePoint == 0x2028
                || codePoint == 0x2029
                || codePoint == 0x202F
                || codePoint == 0x205F
                || codePoint == 0x3000;
    }

    public static List<String> split(String value) {
        List<String> items = new ArrayList<>();
        int start = -1;
        int index = 0;
        while (index < value.length()) {
            int codePoint = value.codePointAt(index);
            if (isWhitespace(codePoint)) {
                if (start >= 0) {
                    items.add(value.substring(start, index));
                    start = -1;
                }
            } else if (start < 0) {
                start = index;
            }
            index += Character.charCount(codePoint);
        }
        if (start >= 0) {
            items.add(value.substring(start));
        }
        return List.copyOf(items);
    }
}
