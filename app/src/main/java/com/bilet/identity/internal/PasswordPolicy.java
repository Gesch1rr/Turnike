package com.bilet.identity.internal;

import java.nio.charset.StandardCharsets;

final class PasswordPolicy {

    private static final int MIN_LENGTH = 8;
    private static final int MAX_UTF8_BYTES = 72;

    private PasswordPolicy() {}

    static boolean isValid(String password) {
        return password != null
                && password.length() >= MIN_LENGTH
                && withinBcryptLimit(password);
    }

    static boolean withinBcryptLimit(String password) {
        return password != null
                && password.getBytes(StandardCharsets.UTF_8).length <= MAX_UTF8_BYTES;
    }
}
