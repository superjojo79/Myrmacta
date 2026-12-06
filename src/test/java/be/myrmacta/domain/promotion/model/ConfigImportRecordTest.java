package be.myrmacta.domain.promotion.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ConfigImportRecordTest {

    private static ConfigImportRecord rec(UUID id, String tenant, String by, Instant at, String ch, String sha, String label,
            String json) {
        return new ConfigImportRecord(id, tenant, by, at, ch, sha, 3, label, 1, 2, 3, 4, json);
    }

    @Test
    void defautsPourLesTextesAbsents() {
        ConfigImportRecord r = rec(UUID.randomUUID(), "t", "u", Instant.EPOCH, "api", "sha", null, null);
        assertThat(r.sourceLabel()).isEmpty();
        assertThat(r.reportJson()).isEqualTo("[]");
        assertThat(r.applied()).isEqualTo(1);
        assertThat(r.failed()).isEqualTo(4);
    }

    @Test
    void conserveLesValeursFournies() {
        ConfigImportRecord r = rec(UUID.randomUUID(), "t", "u", Instant.EPOCH, "api", "sha", "src", "[1]");
        assertThat(r.sourceLabel()).isEqualTo("src");
        assertThat(r.reportJson()).isEqualTo("[1]");
    }

    @Test
    void champsObligatoires() {
        UUID id = UUID.randomUUID();
        assertThatThrownBy(() -> rec(null, "t", "u", Instant.EPOCH, "c", "s", "", "")).hasMessage("id");
        assertThatThrownBy(() -> rec(id, null, "u", Instant.EPOCH, "c", "s", "", "")).hasMessage("tenantId");
        assertThatThrownBy(() -> rec(id, "t", null, Instant.EPOCH, "c", "s", "", "")).hasMessage("performedBy");
        assertThatThrownBy(() -> rec(id, "t", "u", null, "c", "s", "", "")).hasMessage("performedAt");
        assertThatThrownBy(() -> rec(id, "t", "u", Instant.EPOCH, null, "s", "", "")).hasMessage("channel");
        assertThatThrownBy(() -> rec(id, "t", "u", Instant.EPOCH, "c", null, "", "")).hasMessage("bundleSha256");
    }
}
