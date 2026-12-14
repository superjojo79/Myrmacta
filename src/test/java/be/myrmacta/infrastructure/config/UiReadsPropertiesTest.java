package be.myrmacta.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class UiReadsPropertiesTest {

    @Test
    void aNonPositiveLimitFallsBackToTheDefault() {
        assertThat(new UiReadsProperties(0).rateLimitPerMinute()).isEqualTo(60);
        assertThat(new UiReadsProperties(-5).rateLimitPerMinute()).isEqualTo(60);
    }

    @Test
    void aPositiveLimitIsKept() {
        assertThat(new UiReadsProperties(1).rateLimitPerMinute()).isEqualTo(1);
        assertThat(new UiReadsProperties(300).rateLimitPerMinute()).isEqualTo(300);
    }
}
