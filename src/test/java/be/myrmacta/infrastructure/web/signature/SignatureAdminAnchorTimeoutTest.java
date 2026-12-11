package be.myrmacta.infrastructure.web.signature;

import static org.assertj.core.api.Assertions.assertThat;

import be.myrmacta.domain.signature.model.SignatureAnchorReadTimeoutException;
import be.myrmacta.domain.signature.model.SignaturePageTooLargeException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

/**
 * TODO §164 — le délai de lecture du repère n'est plus un conflit 409 qui recopie le message technique.
 * L'avis ne s'applique qu'aux contrôleurs de signature : on appelle le gestionnaire.
 */
class SignatureAdminAnchorTimeoutTest {

    @Test
    void anchorReadTimeoutAnswers422WithItsCodeAndWithoutTheInternalMessage() {
        ProblemDetail problem = new SignatureAdminExceptionHandler().handleAnchorReadTimeout(
                new SignatureAnchorReadTimeoutException(new java.io.IOException("budget")));

        assertThat(problem.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.value());
        assertThat(problem.getProperties()).containsEntry("code", SignatureAnchorReadTimeoutException.CODE);
        assertThat(problem.getDetail()).isEqualTo("La lecture du document a dépassé le délai, recommencez.");
        assertThat(problem.getDetail()).doesNotContain("budget");
    }

    @Test
    void pageTooLargeAnswers422WithItsCodeAndWithoutAskingToResign() {
        ProblemDetail problem = new SignatureAdminExceptionHandler().handlePageTooLarge(new SignaturePageTooLargeException());

        assertThat(problem.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.value());
        assertThat(problem.getTitle()).isEqualTo("Document trop grand");
        assertThat(problem.getProperties()).containsEntry("code", SignaturePageTooLargeException.CODE);
        assertThat(problem.getDetail()).contains("trop grande");
        assertThat(problem.getDetail()).doesNotContain("sans rien changer");
        assertThat(problem.getDetail()).doesNotContain("pixel budget");
    }
}
