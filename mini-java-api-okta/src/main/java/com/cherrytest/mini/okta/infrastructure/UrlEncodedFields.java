package com.cherrytest.mini.okta.infrastructure;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

record UrlEncodedFields(Map<String, String> values) {
    UrlEncodedFields {
        values = Map.copyOf(values);
    }

    static UrlEncodedFields decode(byte[] input, Set<String> fieldNames) {
        Map<String, String> values = new HashMap<>();
        for (Map.Entry<String, String> pair : pairs(input)) {
            if (fieldNames.contains(pair.getKey()) && values.putIfAbsent(pair.getKey(), pair.getValue()) != null) {
                throw new FieldError("duplicate field `" + pair.getKey() + "`");
            }
        }
        return new UrlEncodedFields(values);
    }

    String required(String name) {
        String value = values.get(name);
        if (value == null) {
            throw new FieldError("missing field `" + name + "`");
        }
        return value;
    }

    @Nullable String optional(String name) {
        return values.get(name);
    }

    static List<Map.Entry<String, String>> pairs(byte[] input) {
        List<Map.Entry<String, String>> pairs = new ArrayList<>();
        int start = 0;
        while (start < input.length) {
            int end = start;
            while (end < input.length && input[end] != '&') {
                end++;
            }
            if (end > start) {
                int equals = start;
                while (equals < end && input[equals] != '=') {
                    equals++;
                }
                pairs.add(Map.entry(
                        decoded(input, start, equals), equals < end ? decoded(input, equals + 1, end) : ""));
            }
            start = end + 1;
        }
        return List.copyOf(pairs);
    }

    private static String decoded(byte[] input, int from, int to) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(to - from);
        int index = from;
        while (index < to) {
            byte current = input[index];
            int high = index + 2 < to ? Character.digit(input[index + 1], 16) : -1;
            int low = index + 2 < to ? Character.digit(input[index + 2], 16) : -1;
            if (current == '%' && high >= 0 && low >= 0) {
                bytes.write((high << 4) | low);
                index += 3;
            } else {
                bytes.write(current == '+' ? ' ' : current);
                index++;
            }
        }
        return bytes.toString(StandardCharsets.UTF_8);
    }

    static final class FieldError extends RuntimeException {
        FieldError(String message) {
            super(message);
        }
    }
}
