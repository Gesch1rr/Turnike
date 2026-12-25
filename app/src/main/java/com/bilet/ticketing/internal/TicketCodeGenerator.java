package com.bilet.ticketing.internal;

import java.security.SecureRandom;
import org.springframework.stereotype.Component;

@Component
class TicketCodeGenerator {

    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    private static final int BYTE_LENGTH = 16;

    private final SecureRandom random = new SecureRandom();

    String generate() {
        byte[] bytes = new byte[BYTE_LENGTH];
        random.nextBytes(bytes);
        return encodeBase32(bytes);
    }

    static String encodeBase32(byte[] bytes) {
        StringBuilder out = new StringBuilder(26);
        int buffer = 0;
        int bitsLeft = 0;
        for (byte b : bytes) {
            buffer = (buffer << 8) | (b & 0xFF);
            bitsLeft += 8;
            while (bitsLeft >= 5) {
                bitsLeft -= 5;
                out.append(ALPHABET.charAt((buffer >>> bitsLeft) & 0x1F));
            }
        }
        if (bitsLeft > 0) {
            out.append(ALPHABET.charAt((buffer << (5 - bitsLeft)) & 0x1F));
        }
        return out.toString();
    }
}
