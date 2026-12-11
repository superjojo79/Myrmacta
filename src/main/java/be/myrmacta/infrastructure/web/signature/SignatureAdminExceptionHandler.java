package be.myrmacta.infrastructure.web.signature;

import be.myrmacta.domain.dossier.model.DossierNotFoundException;
import be.myrmacta.domain.signature.model.HostedSignatureException;
import be.myrmacta.domain.signature.model.InvalidCardSignatureInputException;
import be.myrmacta.domain.signature.model.SignatureAnchorReadTimeoutException;
import be.myrmacta.domain.signature.model.SignaturePageTooLargeException;
import be.myrmacta.domain.signature.model.SigningSessionExpiredException;
import be.myrmacta.domain.signature.model.SignedUploadDisabledException;
import be.myrmacta.domain.signature.model.SignedUploadRejectedException;
import be.myrmacta.domain.signature.model.SignedUploadRequiredException;
import be.myrmacta.domain.signature.model.SignedUploadTooLargeException;
import be.myrmacta.infrastructure.security.SecurityAuditLog;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import be.myrmacta.domain.dossier.model.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

/** TODO §72 — erreurs de l'API instructeur des demandes de signature. */
@RestControllerAdvice(assignableTypes = {SignatureAdminController.class, MySignaturesController.class})
class SignatureAdminExceptionHandler {

    @ExceptionHandler(AccessDeniedException.class)
    ProblemDetail handleAccessDenied(AccessDeniedException ex, HttpServletRequest request, Authentication authentication) {
        SecurityAuditLog.accessDenied(request, authentication, ex.getMessage());
        return problem(HttpStatus.FORBIDDEN, "Access denied", ex.getMessage());
    }

    /** Signataire interne sans accès (autre utilisateur, pas son tour, demande close, dossier illisible). */
    @ExceptionHandler(be.myrmacta.domain.workflow.portal.model.PortalAccessDeniedException.class)
    ProblemDetail handleNoAccess(be.myrmacta.domain.workflow.portal.model.PortalAccessDeniedException ex) {
        return problem(HttpStatus.NOT_FOUND, "Signature resource not found", "Ressource introuvable.");
    }

    @ExceptionHandler(DossierNotFoundException.class)
    ProblemDetail handleNotFound(DossierNotFoundException ex) {
        return problem(HttpStatus.NOT_FOUND, "Signature resource not found", ex.getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail handleInvalid(IllegalArgumentException ex) {
        return problem(HttpStatus.BAD_REQUEST, "Invalid signature request", ex.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    ProblemDetail handleConflict(IllegalStateException ex) {
        return problem(HttpStatus.CONFLICT, "Signature conflict", ex.getMessage());
    }

    /** La cérémonie est chez le fournisseur (D-SIGNATURE-LINK). */
    @ExceptionHandler(HostedSignatureException.class)
    ProblemDetail handleHostedSignature(HostedSignatureException ex) {
        return problem(HttpStatus.CONFLICT, "Signature chez le fournisseur",
                "Cette signature se fait sur le site du fournisseur.");
    }

    /** Entrée illisible de la signature dans la page : 400 sans détail (TODO §138, D-EID-BRIDGE). */
    @ExceptionHandler(InvalidCardSignatureInputException.class)
    ProblemDetail handleInvalidCardInput(InvalidCardSignatureInputException ex) {
        return problem(HttpStatus.BAD_REQUEST, "Saisie invalide", "Entrée illisible.");
    }

    /** Page ou image au-delà du plafond : pas de condensé, donc pas de saisie du PIN (TODO §164). */
    @ExceptionHandler(SignaturePageTooLargeException.class)
    ProblemDetail handlePageTooLarge(SignaturePageTooLargeException ex) {
        ProblemDetail problem = problem(HttpStatus.UNPROCESSABLE_ENTITY, "Document trop grand",
                "Ce document a une page ou une image trop grande pour être signé ici. Contactez la personne qui vous l'a envoyé.");
        problem.setProperty("code", SignaturePageTooLargeException.codeOf(ex));
        return problem;
    }

    /** Lecture du repère au-delà du délai : le signataire recommence, sans le message technique (TODO §164). */
    @ExceptionHandler(SignatureAnchorReadTimeoutException.class)
    ProblemDetail handleAnchorReadTimeout(SignatureAnchorReadTimeoutException ex) {
        ProblemDetail problem = problem(HttpStatus.UNPROCESSABLE_ENTITY, "Lecture du document trop longue",
                "La lecture du document a dépassé le délai, recommencez.");
        problem.setProperty("code", SignatureAnchorReadTimeoutException.codeOf(ex));
        return problem;
    }

    /** Préparation trop ancienne ou dans le futur : le signataire recommence (TODO §138). */
    @ExceptionHandler(SigningSessionExpiredException.class)
    ProblemDetail handleSigningSessionExpired(SigningSessionExpiredException ex) {
        ProblemDetail problem = problem(HttpStatus.UNPROCESSABLE_ENTITY, "Session de signature expirée",
                "La session de signature a expiré, recommencez.");
        problem.setProperty("code", "SIGNING_SESSION_EXPIRED");
        return problem;
    }

    /** Téléversement désactivé par l'exploitant : 409 avec son code (TODO §138). */
    @ExceptionHandler(SignedUploadDisabledException.class)
    ProblemDetail handleSignedUploadDisabled(SignedUploadDisabledException ex) {
        ProblemDetail problem = problem(HttpStatus.CONFLICT, "Téléversement désactivé",
                "Le téléversement d'un PDF signé n'est pas offert.");
        problem.setProperty("code", "SIGNED_UPLOAD_DISABLED");
        return problem;
    }

    /** Signature apportée : le clic « Signer » est refusé, il faut téléverser le PDF signé (TODO §138). */
    @ExceptionHandler(SignedUploadRequiredException.class)
    ProblemDetail handleSignedUploadRequired(SignedUploadRequiredException ex) {
        ProblemDetail problem = problem(HttpStatus.CONFLICT, "Téléversement requis",
                "Cette signature se fait en téléversant le PDF signé.");
        problem.setProperty("code", "SIGNED_UPLOAD_REQUIRED");
        return problem;
    }

    /** PDF signé refusé : le motif ne décrit que le fichier du signataire, il lui est restitué tel quel (TODO §138). */
    @ExceptionHandler(SignedUploadRejectedException.class)
    ProblemDetail handleSignedUploadRejected(SignedUploadRejectedException ex) {
        ProblemDetail problem = problem(HttpStatus.UNPROCESSABLE_ENTITY, "Document signé refusé",
                "Le document signé a été refusé.");
        problem.setProperty("code", ex.rejection().name());
        return problem;
    }

    @ExceptionHandler({SignedUploadTooLargeException.class, MaxUploadSizeExceededException.class})
    ProblemDetail handleTooLarge(Exception ex) {
        return problem(HttpStatus.PAYLOAD_TOO_LARGE, "Fichier trop volumineux", "Le fichier dépasse la taille autorisée.");
    }

    private static ProblemDetail problem(HttpStatus status, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        return problem;
    }
}
