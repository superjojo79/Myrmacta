package be.myrmacta.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class UiReadsPropertiesTest {

    @Test
    void aNonPositiveLimitFallsBackToTheDefault() {
        assertThat(new UiReadsProperties(0, 0).rateLimitPerMinute()).isEqualTo(60);
        assertThat(new UiReadsProperties(-5, -1).rateLimitPerMinute()).isEqualTo(60);
    }

    @Test
    void aPositiveLimitIsKept() {
        assertThat(new UiReadsProperties(1, 1).rateLimitPerMinute()).isEqualTo(1);
        assertThat(new UiReadsProperties(300, 2).rateLimitPerMinute()).isEqualTo(300);
    }

    @Test
    void theConcurrencyCapDefaultsAndIsKept() {
        assertThat(new UiReadsProperties(1, 0).maxConcurrent()).isEqualTo(16);
        assertThat(new UiReadsProperties(1, -3).maxConcurrent()).isEqualTo(16);
        assertThat(new UiReadsProperties(1, 1).maxConcurrent()).isEqualTo(1);
        assertThat(new UiReadsProperties(1, 40).maxConcurrent()).isEqualTo(40);
    }
}
