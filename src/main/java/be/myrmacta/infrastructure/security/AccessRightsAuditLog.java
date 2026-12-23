package be.myrmacta.infrastructure.security;

import be.myrmacta.domain.dossier.model.DossierPermission;
import be.myrmacta.domain.user.model.UserGroup;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * §182 — qui donne ou retire un droit, dans le journal {@code SECURITY_AUDIT}. Appelé par les adaptateurs de
 * persistance, seul passage commun à tous les chemins d'écriture : seuls les changements effectifs sont écrits, et après
 * la validation de la transaction.
 */
public final class AccessRightsAuditLog {

    private static final Logger LOGGER = LoggerFactory.getLogger("SECURITY_AUDIT");

    /** Espaces, séparateurs et caractères de contrôle ou de format ; {@code =} fabriquerait un champ. */
    private static final Pattern UNSAFE = Pattern.compile("[\\s\\p{Z}\\p{C}=]");

    private static final int MAX_VALUE_CHARS = 256;

    private AccessRightsAuditLog() {
    }

    /** Droit d'une personne ({@code user}) ou d'un groupe ({@code group}) sur un type ; {@code null} : aucun droit. */
    public static void typeRight(String dossierTypeCode, String subjectKind, String subject,
            DossierPermission before, DossierPermission after) {
        if (before == after) {
            return;
        }
        String actor = actor();
        afterCommit(() -> LOGGER.info(
                "event=access_right_changed actor={} dossierType={} subjectKind={} subject={} from={} to={}",
                actor, safe(dossierTypeCode), subjectKind, safe(subject), name(before), name(after)));
    }

    /**
     * Composition d'un groupe, qui porte les droits de ses membres : {@code before} nul à la création, {@code after} nul à la
     * suppression. Le libellé ne donne aucun droit et n'est pas tracé.
     */
    public static void group(UserGroup before, UserGroup after) {
        String actor = actor();
        String code = before == null ? after.code() : before.code();
        ids(actor, code, "member", before == null ? Set.of() : before.memberIds(), after == null ? Set.of() : after.memberIds());
        ids(actor, code, "responsible", before == null ? Set.of() : before.responsibleIds(),
                after == null ? Set.of() : after.responsibleIds());
        String from = before == null ? null : before.idpGroup();
        String to = after == null ? null : after.idpGroup();
        if (!Objects.equals(from, to)) {
            afterCommit(() -> LOGGER.info("event=user_group_idp_changed actor={} group={} from={} to={}",
                    actor, safe(code), safe(from), safe(to)));
        }
        if (after == null) {
            afterCommit(() -> LOGGER.info("event=user_group_deleted actor={} group={}", actor, safe(code)));
        }
    }

    private static void ids(String actor, String code, String role, Set<String> before, Set<String> after) {
        changed(actor, code, role + "_added", after, before);
        changed(actor, code, role + "_removed", before, after);
    }

    private static void changed(String actor, String code, String change, Set<String> from, Set<String> without) {
        Set<String> difference = new TreeSet<>(from);
        difference.removeAll(without);
        for (String subject : difference) {
            afterCommit(() -> LOGGER.info("event=user_group_changed actor={} group={} change={} subject={}",
                    actor, safe(code), change, safe(subject)));
        }
    }

    /** Le {@code sub} du jeton, comme les droits eux-mêmes ; {@code system} hors de toute requête. */
    private static String actor() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null) {
            return "system";
        }
        return safe(authentication.getPrincipal() instanceof OidcUser user ? user.getSubject() : authentication.getName());
    }

    private static String name(DossierPermission permission) {
        return permission == null ? "none" : permission.name();
    }

    private static String safe(String value) {
        if (value == null) {
            return "none";
        }
        String cleaned = UNSAFE.matcher(value).replaceAll("_");
        return cleaned.length() > MAX_VALUE_CHARS ? cleaned.substring(0, MAX_VALUE_CHARS) : cleaned;
    }

    private static void afterCommit(Runnable line) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            line.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                line.run();
            }
        });
    }
}
