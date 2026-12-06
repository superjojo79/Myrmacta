package be.myrmacta.domain.assistant.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class AssistantLimitsTest {

    @Test
    void defaultsExposentLesValeursDocumentees() {
        AssistantLimits l = AssistantLimits.defaults();
        assertThat(l.maxToolRoundsPerTurn()).isEqualTo(12);
        assertThat(l.maxTurnsPerConversation()).isEqualTo(60);
        assertThat(l.maxTokensPerConversation()).isEqualTo(400_000L);
        assertThat(l.maxTokensPerTenantPerDay()).isEqualTo(3_000_000L);
        assertThat(l.maxOutputTokens()).isEqualTo(4096);
        assertThat(l.maxMessageChars()).isEqualTo(8000);
        assertThat(l.maxToolResultCharsToModel()).isEqualTo(12_000);
        assertThat(l.maxStoredToolResultChars()).isEqualTo(4000);
    }

    @Test
    void uneValeurAUnEstAcceptee() {
        assertThat(new AssistantLimits(1, 1, 1, 1, 1, 1, 1, 1).maxToolRoundsPerTurn()).isEqualTo(1);
    }

    @Test
    void chaqueChampNulOuNegatifEstRefuse() {
        for (int i = 0; i < 8; i++) {
            for (int bad : new int[] {0, -1}) {
                int[] v = {1, 1, 1, 1, 1, 1, 1, 1};
                v[i] = bad;
                assertThatThrownBy(() -> new AssistantLimits(v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7]))
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessageContaining("positive");
            }
        }
    }
}
