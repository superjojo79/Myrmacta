package be.myrmacta.infrastructure.persistence.mailroom;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** TODO §175 (D-EBOX-FAILURE) — le motif affiché à l'administrateur vient d'une liste fermée. */
class EboxFailureReasonTest {

    @Test
    void aKnownCodeIsKeptAndAnythingElseBecomesFailure() {
        assertThat(JpaEboxReadJournalAdapter.reason("HTTP_403")).isEqualTo("HTTP_403");
        assertThat(JpaEboxReadJournalAdapter.reason("DossierFieldValidationException"))
                .isEqualTo("DossierFieldValidationException");
        assertThat(JpaEboxReadJournalAdapter.reason("notes: secret")).isEqualTo("FAILURE");
        assertThat(JpaEboxReadJournalAdapter.reason("HTTP_403 secret")).isEqualTo("FAILURE");
        assertThat(JpaEboxReadJournalAdapter.reason(null)).isEqualTo("FAILURE");
    }
}
