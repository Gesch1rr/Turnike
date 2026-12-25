package com.bilet.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Locale;
import org.junit.jupiter.api.Test;

class IdentityTest {

    @Test
    void AUTH_01b_turkce_locale_ile_normalizasyon() {
        Locale previous = Locale.getDefault();
        Locale.setDefault(Locale.of("tr", "TR"));
        try {
            assertThat(EmailNormalizer.normalize(" AYSIN.ID@X.COM ")).isEqualTo("aysin.id@x.com");
        } finally {
            Locale.setDefault(previous);
        }
    }

    @Test
    void AUTH_03a_sifre_uzunlugu_sinirlari() {
        assertThat(PasswordPolicy.isValid("a".repeat(7))).isFalse();
        assertThat(PasswordPolicy.isValid("a".repeat(8))).isTrue();
        assertThat(PasswordPolicy.isValid("a".repeat(72))).isTrue();
        assertThat(PasswordPolicy.isValid("a".repeat(73))).isFalse();
        assertThat(PasswordPolicy.isValid("\u015f".repeat(36))).isTrue();
        assertThat(PasswordPolicy.isValid("\u015f".repeat(37))).isFalse();
        assertThat(PasswordPolicy.isValid("\u015f".repeat(35) + "aaa")).isFalse();
    }
}
