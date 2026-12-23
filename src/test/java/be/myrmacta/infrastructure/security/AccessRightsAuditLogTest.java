package be.myrmacta.infrastructure.security;

import static org.assertj.core.api.Assertions.assertThat;

import be.myrmacta.domain.dossier.model.DossierPermission;
import be.myrmacta.domain.user.model.UserGroup;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class AccessRightsAuditLogTest {

    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private Logger logger;

    @BeforeEach
    void attach() {
        logger = (Logger) LoggerFactory.getLogger("SECURITY_AUDIT");
        appender.start();
        logger.addAppender(appender);
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("admin-1", "n/a"));
    }

    @AfterEach
    void detach() {
        logger.detachAppender(appender);
        SecurityContextHolder.clearContext();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private List<String> lines() {
        return appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    private static UserGroup group(String idpGroup, Set<String> members, Set<String> responsibles) {
        return new UserGroup("t", "COMPTA", "Compta", idpGroup, members, responsibles);
    }

    @Test
    void aTypeRightSaysWhoGaveWhatToWhomAndWhatItReplaced() {
        AccessRightsAuditLog.typeRight("NOTE", "user", "u1", null, DossierPermission.VIEW);
        AccessRightsAuditLog.typeRight("NOTE", "group", "COMPTA", DossierPermission.VIEW, DossierPermission.EDIT);
        AccessRightsAuditLog.typeRight("NOTE", "user", "u1", DossierPermission.EDIT, null);

        assertThat(lines()).containsExactly(
                "event=access_right_changed actor=admin-1 dossierType=NOTE subjectKind=user subject=u1 from=none to=VIEW",
                "event=access_right_changed actor=admin-1 dossierType=NOTE subjectKind=group subject=COMPTA from=VIEW to=EDIT",
                "event=access_right_changed actor=admin-1 dossierType=NOTE subjectKind=user subject=u1 from=EDIT to=none");
    }

    @Test
    void anUnchangedRightIsNotJournalled() {
        AccessRightsAuditLog.typeRight("NOTE", "user", "u1", DossierPermission.VIEW, DossierPermission.VIEW);
        AccessRightsAuditLog.typeRight("NOTE", "user", "u1", null, null);

        assertThat(lines()).isEmpty();
    }

    @Test
    void membersResponsiblesAndIdpGroupAreComparedOneByOne() {
        AccessRightsAuditLog.group(group("/old", Set.of("a", "b"), Set.of("r")), group("/new", Set.of("b", "c"), Set.of("s")));

        assertThat(lines()).containsExactly(
                "event=user_group_changed actor=admin-1 group=COMPTA change=member_added subject=c",
                "event=user_group_changed actor=admin-1 group=COMPTA change=member_removed subject=a",
                "event=user_group_changed actor=admin-1 group=COMPTA change=responsible_added subject=s",
                "event=user_group_changed actor=admin-1 group=COMPTA change=responsible_removed subject=r",
                "event=user_group_idp_changed actor=admin-1 group=COMPTA from=/old to=/new");
    }

    @Test
    void severalMembersAreListedInOrder() {
        AccessRightsAuditLog.group(group(null, Set.of(), Set.of()), group(null, Set.of("z", "a", "m"), Set.of()));

        assertThat(lines()).extracting(l -> l.substring(l.indexOf("subject="))).containsExactly("subject=a", "subject=m", "subject=z");
    }

    @Test
    void aCreatedGroupTracesItsIdpGroupAndADeletedOneEverythingItCarried() {
        AccessRightsAuditLog.group(null, group("/svc", Set.of(), Set.of()));
        AccessRightsAuditLog.group(group("/svc", Set.of("a"), Set.of()), null);

        assertThat(lines()).containsExactly(
                "event=user_group_idp_changed actor=admin-1 group=COMPTA from=none to=/svc",
                "event=user_group_changed actor=admin-1 group=COMPTA change=member_removed subject=a",
                "event=user_group_idp_changed actor=admin-1 group=COMPTA from=/svc to=none",
                "event=user_group_deleted actor=admin-1 group=COMPTA");
    }

    @Test
    void aLabelChangeIsNotARightChange() {
        AccessRightsAuditLog.group(group(null, Set.of("a"), Set.of()), new UserGroup("t", "COMPTA", "Autre", null, Set.of("a")));

        assertThat(lines()).isEmpty();
    }

    @Test
    void aTypedValueCannotForgeALineOrAField() {
        AccessRightsAuditLog.typeRight("NOTE", "user", "u1\nevent=fake to=EDIT\u2028x", null, DossierPermission.VIEW);
        AccessRightsAuditLog.typeRight("NOTE", "user", "a".repeat(300), null, DossierPermission.VIEW);
        AccessRightsAuditLog.typeRight("NOTE", "user", "a".repeat(256), null, DossierPermission.VIEW);

        assertThat(lines().get(0)).contains("subject=u1_event_fake_to_EDIT_x from=none").doesNotContain("\n");
        assertThat(lines().get(1)).contains("subject=" + "a".repeat(256) + " from=");
        assertThat(lines().get(2)).contains("subject=" + "a".repeat(256) + " from=");
    }

    @Test
    void theActorIsTheSubjectOfTheTokenAndSystemWithoutOne() {
        DefaultOidcUser user = new DefaultOidcUser(List.of(), new OidcIdToken("v", Instant.EPOCH, Instant.MAX,
                Map.of("sub", "sub-42", "preferred_username", "jane")), "preferred_username");
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken(user, "n/a"));
        AccessRightsAuditLog.typeRight("NOTE", "user", "u1", null, DossierPermission.VIEW);
        SecurityContextHolder.clearContext();
        AccessRightsAuditLog.typeRight("NOTE", "user", "u1", null, DossierPermission.VIEW);

        assertThat(lines().get(0)).contains("actor=sub-42 ");
        assertThat(lines().get(1)).contains("actor=system ");
    }

    @Test
    void insideATransactionNothingIsWrittenBeforeTheCommit() {
        TransactionSynchronizationManager.initSynchronization();

        AccessRightsAuditLog.typeRight("NOTE", "user", "u1", null, DossierPermission.VIEW);
        assertThat(lines()).isEmpty();
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);

        assertThat(lines()).hasSize(1);
    }
}
