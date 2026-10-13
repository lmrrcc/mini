package com.cherrytest.mini.okta.domain;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

public record RedirectUri(
        String scheme,
        String username,
        String password,
        String host,
        @Nullable Integer port,
        String path,
        @Nullable String query,
        boolean hasFragment) {
    private static final int HTTP_PORT = 80;
    private static final int HTTPS_PORT = 443;
    private static final int MAXIMUM_PORT = 65535;
    private static final String FORBIDDEN_HOST_CHARACTERS = " #%/:<>?@[\\]^|";

    public static void validate(List<String> allowlist, String raw) {
        RedirectUri uri = parse(raw);
        if (uri.hasFragment() || !uri.username().isEmpty() || !uri.password().isEmpty()) {
            throw invalid();
        }
        if (!allowlist.contains(raw)) {
            throw OktaError.invalidRequest("redirect_uri not allowed");
        }
    }

    public static RedirectUri parse(String raw) {
        String input = cleaned(raw);
        int colon = schemeEnd(input);
        if (colon < 0) {
            throw invalid();
        }
        String scheme = input.substring(0, colon).toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw invalid();
        }
        String rest = input.substring(colon + 1);
        int start = 0;
        while (start < rest.length() && (rest.charAt(start) == '/' || rest.charAt(start) == '\\')) {
            start++;
        }
        int end = start;
        while (end < rest.length() && "/\\?#".indexOf(rest.charAt(end)) < 0) {
            end++;
        }
        String authority = rest.substring(start, end);
        String remainder = rest.substring(end);
        int at = authority.lastIndexOf('@');
        String userInfo = at < 0 ? "" : authority.substring(0, at);
        int separator = userInfo.indexOf(':');
        String hostAndPort = authority.substring(at + 1);
        int hash = remainder.indexOf('#');
        String beforeFragment = hash < 0 ? remainder : remainder.substring(0, hash);
        int question = beforeFragment.indexOf('?');
        String path = (question < 0 ? beforeFragment : beforeFragment.substring(0, question)).replace('\\', '/');
        int portSeparator = portSeparator(hostAndPort);
        String host = host(portSeparator < 0 ? hostAndPort : hostAndPort.substring(0, portSeparator));
        return new RedirectUri(
                scheme,
                separator < 0 ? userInfo : userInfo.substring(0, separator),
                separator < 0 ? "" : userInfo.substring(separator + 1),
                host,
                port(scheme, portSeparator < 0 ? "" : hostAndPort.substring(portSeparator + 1)),
                path.isEmpty() ? "/" : path,
                question < 0 ? null : beforeFragment.substring(question + 1),
                hash >= 0);
    }

    public String origin() {
        return scheme + "://" + host + (port == null ? "" : ":" + port);
    }

    public String withQueryPairs(List<Map.Entry<String, String>> pairs) {
        StringBuilder serialized = new StringBuilder(origin().length() + path.length() + 64);
        serialized.append(scheme).append("://");
        if (!username.isEmpty() || !password.isEmpty()) {
            serialized.append(username);
            if (!password.isEmpty()) {
                serialized.append(':').append(password);
            }
            serialized.append('@');
        }
        serialized.append(host);
        if (port != null) {
            serialized.append(':').append(port);
        }
        serialized.append(path).append('?');
        boolean separatorNeeded = query != null && !query.isEmpty();
        if (query != null) {
            serialized.append(query);
        }
        for (Map.Entry<String, String> pair : pairs) {
            if (separatorNeeded) {
                serialized.append('&');
            }
            serialized.append(formEncoded(pair.getKey())).append('=').append(formEncoded(pair.getValue()));
            separatorNeeded = true;
        }
        return serialized.toString();
    }

    static String formEncoded(String value) {
        StringBuilder encoded = new StringBuilder(value.length());
        for (byte item : value.getBytes(StandardCharsets.UTF_8)) {
            int unsigned = item & 0xFF;
            if (Pkce.asciiAlphanumeric(unsigned) || "*-._".indexOf(unsigned) >= 0) {
                encoded.append((char) unsigned);
            } else if (unsigned == ' ') {
                encoded.append('+');
            } else {
                encoded.append('%').append(HexFormat.of().withUpperCase().toHexDigits(item));
            }
        }
        return encoded.toString();
    }

    private static String cleaned(String raw) {
        int start = 0;
        int end = raw.length();
        while (start < end && raw.charAt(start) <= ' ') {
            start++;
        }
        while (end > start && raw.charAt(end - 1) <= ' ') {
            end--;
        }
        StringBuilder cleaned = new StringBuilder(end - start);
        for (int index = start; index < end; index++) {
            char character = raw.charAt(index);
            if (character != '\t' && character != '\n' && character != '\r') {
                cleaned.append(character);
            }
        }
        return cleaned.toString();
    }

    private static int schemeEnd(String input) {
        if (input.isEmpty() || !asciiLetter(input.charAt(0))) {
            return -1;
        }
        for (int index = 1; index < input.length(); index++) {
            char character = input.charAt(index);
            if (character == ':') {
                return index;
            }
            if (!asciiLetter(character) && !(character >= '0' && character <= '9') && "+-.".indexOf(character) < 0) {
                return -1;
            }
        }
        return -1;
    }

    private static boolean asciiLetter(char character) {
        return (character >= 'A' && character <= 'Z') || (character >= 'a' && character <= 'z');
    }

    private static int portSeparator(String hostAndPort) {
        if (hostAndPort.startsWith("[")) {
            int closing = hostAndPort.indexOf(']');
            if (closing < 0) {
                throw invalid();
            }
            if (closing + 1 == hostAndPort.length()) {
                return -1;
            }
            if (hostAndPort.charAt(closing + 1) != ':') {
                throw invalid();
            }
            return closing + 1;
        }
        return hostAndPort.lastIndexOf(':');
    }

    private static String host(String raw) {
        if (raw.startsWith("[")) {
            String address = raw.substring(1, raw.length() - 1);
            if (address.isEmpty() || !address.chars().allMatch(character -> Character.digit(character, 16) >= 0
                    || character == ':'
                    || character == '.')) {
                throw invalid();
            }
            return raw.toLowerCase(Locale.ROOT);
        }
        String decoded = percentDecoded(raw);
        if (decoded.isEmpty() || decoded.chars().anyMatch(character -> character < ' '
                || character == 0x7F
                || FORBIDDEN_HOST_CHARACTERS.indexOf(character) >= 0)) {
            throw invalid();
        }
        return decoded.toLowerCase(Locale.ROOT);
    }

    private static String percentDecoded(String raw) {
        byte[] bytes = raw.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream decoded = new ByteArrayOutputStream(bytes.length);
        for (int index = 0; index < bytes.length; index++) {
            int high = index + 2 < bytes.length ? Character.digit(bytes[index + 1], 16) : -1;
            int low = index + 2 < bytes.length ? Character.digit(bytes[index + 2], 16) : -1;
            if (bytes[index] == '%' && high >= 0 && low >= 0) {
                decoded.write(high << 4 | low);
                index += 2;
            } else {
                decoded.write(bytes[index]);
            }
        }
        return decoded.toString(StandardCharsets.UTF_8);
    }

    private static @Nullable Integer port(String scheme, String raw) {
        if (raw.isEmpty()) {
            return null;
        }
        if (!raw.chars().allMatch(character -> character >= '0' && character <= '9')) {
            throw invalid();
        }
        String significant = raw.replaceFirst("^0+(?=.)", "");
        if (significant.length() > 5 || Integer.parseInt(significant) > MAXIMUM_PORT) {
            throw invalid();
        }
        int value = Integer.parseInt(significant);
        boolean defaultPort =
                (scheme.equals("http") && value == HTTP_PORT) || (scheme.equals("https") && value == HTTPS_PORT);
        return defaultPort ? null : value;
    }

    private static OktaError invalid() {
        return OktaError.invalidRequest("invalid redirect_uri");
    }
}
