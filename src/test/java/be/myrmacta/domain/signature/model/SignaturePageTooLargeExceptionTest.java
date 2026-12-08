package be.myrmacta.domain.signature.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** TODO §164 — le code du refus est stable, et absent pour une autre erreur. */
class SignaturePageTooLargeExceptionTest {

    @Test
    void codeIsDedicatedAndOnlyReportedForThisRefusal() {
        SignaturePageTooLargeException refusal = new SignaturePageTooLargeException();

        assertThat(SignaturePageTooLargeException.CODE).isEqualTo("SIGNATURE_PAGE_TOO_LARGE");
        assertThat(refusal).hasMessage("document page or image exceeds the pixel budget");
        assertThat(SignaturePageTooLargeException.codeOf(refusal)).isEqualTo(SignaturePageTooLargeException.CODE);
        assertThat(SignaturePageTooLargeException.codeOf(new IllegalStateException("other"))).isNull();
        assertThat(SignaturePageTooLargeException.codeOf(null)).isNull();
    }
}
