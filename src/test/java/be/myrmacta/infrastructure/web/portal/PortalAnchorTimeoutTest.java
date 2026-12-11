package be.myrmacta.infrastructure.web.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import be.myrmacta.domain.signature.model.SignatureAnchorReadTimeoutException;
import be.myrmacta.domain.signature.model.SignaturePageTooLargeException;
import be.myrmacta.infrastructure.security.ClientIpResolver;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

/**
 * TODO §164 — le délai de lecture du repère n'est plus un 500 du portail. L'avis ne s'applique qu'aux
 * contrôleurs du portail : on appelle le gestionnaire, comme le ferait Spring pour ces contrôleurs.
 */
class PortalAnchorTimeoutTest {

    @Test
    void anchorReadTimeoutAnswers422WithItsCodeAndWithoutTheInternalMessage() {
        PortalExceptionHandler handler = new PortalExceptionHandler(new SimpleMeterRegistry(), mock(ClientIpResolver.class));

        ProblemDetail problem = handler.handleAnchorReadTimeout(
                new SignatureAnchorReadTimeoutException(new java.io.IOException("budget")));

        assertThat(problem.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.value());
        assertThat(problem.getProperties()).containsEntry("code", SignatureAnchorReadTimeoutException.CODE);
        assertThat(problem.getDetail()).isEqualTo("La lecture du document a dépassé le délai, recommencez.");
        assertThat(problem.getDetail()).doesNotContain("budget");
    }

    @Test
    void pageTooLargeAnswers422WithItsCodeAndWithoutAskingToResign() {
        PortalExceptionHandler handler = new PortalExceptionHandler(new SimpleMeterRegistry(), mock(ClientIpResolver.class));

        ProblemDetail problem = handler.handlePageTooLarge(new SignaturePageTooLargeException());

        assertThat(problem.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.value());
        assertThat(problem.getTitle()).isEqualTo("Document trop grand");
        assertThat(problem.getProperties()).containsEntry("code", SignaturePageTooLargeException.CODE);
        assertThat(problem.getDetail()).contains("trop grande");
        assertThat(problem.getDetail()).doesNotContain("sans rien changer");
        assertThat(problem.getDetail()).doesNotContain("pixel budget");
    }
}
