package com.cherrytest.mini.okta.infrastructure;

final class HeaderText {
    private HeaderText() {}

    static boolean visible(String value) {
        return value.chars().allMatch(character -> (character >= ' ' && character < 0x7F) || character == '\t');
    }
}
