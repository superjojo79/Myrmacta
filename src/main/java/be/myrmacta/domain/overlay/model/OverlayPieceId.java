package be.myrmacta.domain.overlay.model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;
import java.util.UUID;

/**
 * TODO §200 (D-OVERLAY-PIECES) — identifiant déterministe d'une pièce déposée par un overlay, dérivé de l'identité de
 * l'appel (tenant, dossier, instance de process, exécution, activité, overlay) et du nom du dépôt, jamais du contenu :
 * le rejeu du même job retrouve le même identifiant et ne crée pas de seconde pièce, même si l'entrée horodatée a
 * changé. Deux activités, deux instances, deux dossiers ou deux noms différents donnent des identifiants différents,
 * même à contenu égal. La clé primaire de {@code dossier_element} porte l'unicité.
 */
public final class OverlayPieceId {

    private static final String DOMAIN = "myrmacta-overlay-piece-v1";

    private OverlayPieceId() {}

    public static UUID derive(
            String tenantId,
            UUID dossierId,
            String processInstanceId,
            String executionId,
            String activityId,
            String overlayId,
            String depositName) {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(dossierId, "dossierId");
        Objects.requireNonNull(processInstanceId, "processInstanceId");
        Objects.requireNonNull(executionId, "executionId");
        Objects.requireNonNull(activityId, "activityId");
        Objects.requireNonNull(overlayId, "overlayId");
        Objects.requireNonNull(depositName, "depositName");
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        String[] parts = {
            DOMAIN, tenantId, dossierId.toString(), processInstanceId, executionId, activityId, overlayId, depositName
        };
        for (String part : parts) {
            digest.update(part.getBytes(StandardCharsets.UTF_8));
            // Séparateur non ambigu : un nom de dépôt ne peut pas contenir NUL (OverlayNames refuse les contrôles).
            digest.update((byte) 0);
        }
        byte[] hash = digest.digest();
        // UUID version 5 (nom) et variante RFC 4122, dérivé de SHA-256 tronqué à 128 bits.
        hash[6] = (byte) ((hash[6] & 0x0f) | 0x50);
        hash[8] = (byte) ((hash[8] & 0x3f) | 0x80);
        long most = 0;
        long least = 0;
        for (int i = 0; i < 8; i++) {
            most = (most << 8) | (hash[i] & 0xffL);
        }
        for (int i = 8; i < 16; i++) {
            least = (least << 8) | (hash[i] & 0xffL);
        }
        return new UUID(most, least);
    }
}
