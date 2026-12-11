package be.myrmacta.domain.mailroom.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** TODO §166 (D-EBOX-PARTITION-NOTICE) — le détail du contrôle est toujours présent (vide pour un 403). */
class EboxPartitionCheckTest {

    @Test
    void aMissingPartitionNamesItsDetail_andAForbiddenCheckHasAnEmptyDetail() {
        assertThat(new EboxPartitionCheck(EboxPartitionCheck.MISSING, "myrmacta-rh").detail()).isEqualTo("myrmacta-rh");
        assertThat(new EboxPartitionCheck(EboxPartitionCheck.FORBIDDEN, "").code()).isEqualTo("FORBIDDEN");
    }

    @Test
    void aNullDetailIsRefused() {
        assertThatThrownBy(() -> new EboxPartitionCheck(EboxPartitionCheck.MISSING, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("detail");
    }
}
