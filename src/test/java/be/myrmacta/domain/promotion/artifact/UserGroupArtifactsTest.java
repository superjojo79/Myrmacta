package be.myrmacta.domain.promotion.artifact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.promotion.model.ArtifactType;
import be.myrmacta.domain.promotion.model.BundleEntry;
import be.myrmacta.domain.promotion.model.InvalidBundleException;
import be.myrmacta.domain.promotion.model.PlanAction;
import be.myrmacta.domain.promotion.model.doc.ConfigDocs.UserGroupDoc;
import be.myrmacta.domain.user.model.UserGroup;
import be.myrmacta.domain.user.port.in.UserGroupsUseCase;
import be.myrmacta.infrastructure.promotion.JsonArtifactCodec;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/** TODO §117 (D-PROMO-GROUP) — export sans membres, plan et application d'un groupe. */
class UserGroupArtifactsTest {

    private static final String TENANT = "tenant_dev";
    private static final JsonArtifactCodec CODEC = new JsonArtifactCodec();

    private final List<UserGroup> stored = new ArrayList<>();
    private UserGroupsUseCase groups;
    private UserGroupArtifacts artifacts;

    @BeforeEach
    void setUp() {
        groups = Mockito.mock(UserGroupsUseCase.class);
        when(groups.list()).thenAnswer(inv -> List.copyOf(stored));
        when(groups.get(any())).thenAnswer(inv -> stored.stream()
                .filter(g -> g.code().equals(inv.getArgument(0)))
                .findFirst()
                .orElseThrow());
        when(groups.create(any(), any(), any())).thenAnswer(inv -> remember(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2)));
        when(groups.update(any(), any(), any())).thenAnswer(inv -> {
            stored.removeIf(g -> g.code().equals(inv.getArgument(0)));
            return remember(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2));
        });
        artifacts = new UserGroupArtifacts(groups, CODEC);
    }

    private UserGroup remember(String code, String label, String idp) {
        UserGroup created = new UserGroup(TENANT, code, label, idp, Set.of());
        stored.add(created);
        return created;
    }

    private static BundleEntry entry(UserGroupDoc doc) {
        return new BundleEntry(ArtifactType.USER_GROUP, doc.code(), CODEC.encode(doc));
    }

    @Test
    void exportListsGroupsByCode_withoutTheirMembers() {
        assertThat(artifacts.export()).isEmpty();
        stored.add(new UserGroup(TENANT, "COMPTA", "Compta", "idp-compta", Set.of("alice")));
        stored.add(new UserGroup(TENANT, "RH", "Ressources", null, Set.of("bob")));

        List<BundleEntry> exported = artifacts.export();

        assertThat(exported).extracting(BundleEntry::key).containsExactly("COMPTA", "RH");
        assertThat(exported).allSatisfy(entry -> assertThat(entry.type()).isEqualTo(ArtifactType.USER_GROUP));
        String json = exported.getFirst().text() + exported.get(1).text();
        assertThat(json).contains("Compta", "Ressources", "idp-compta").doesNotContain("alice", "bob");
        assertThat(artifacts.existingCodes()).containsExactlyInAnyOrder("COMPTA", "RH");
    }

    @Test
    void planFindsTheGroupByItsCode_amongOthers() {
        stored.add(new UserGroup(TENANT, "RH", "Ressources", "idp-rh", Set.of()));
        stored.add(new UserGroup(TENANT, "COMPTA", "Compta", "idp-compta", Set.of()));

        var plan = artifacts.plan(entry(new UserGroupDoc("COMPTA", "Compta", "idp-compta")), Map.of(), TENANT);

        assertThat(plan.action()).isEqualTo(PlanAction.UNCHANGED);
        assertThat(plan.reason()).isEmpty();
    }

    @Test
    void aFileWhoseNameDisagreesWithTheGroupCodeIsRefused() {
        BundleEntry forged = new BundleEntry(ArtifactType.USER_GROUP, "RH", CODEC.encode(new UserGroupDoc("COMPTA", "Compta", null)));

        assertThatThrownBy(() -> artifacts.plan(forged, Map.of(), TENANT))
                .isInstanceOf(InvalidBundleException.class)
                .hasMessageContaining("agree");
        verify(groups, never()).create(any(), any(), any());
    }

    @Test
    void createSubstitutesTheIdentityProviderGroup_andUpdateKeepsTheOneAlreadyHere() {
        var created = artifacts.plan(entry(new UserGroupDoc("RH", "Ressources", "{{IDP}}")), Map.of("IDP", "  rh-prod  "), TENANT);
        assertThat(created.action()).isEqualTo(PlanAction.CREATE);

        assertThat(artifacts.apply(entry(new UserGroupDoc("RH", "Ressources", "{{IDP}}")), PlanAction.CREATE, Map.of("IDP", "rh-prod")))
                .isEqualTo("created without members: add them on this instance");
        verify(groups).create("RH", "Ressources", "rh-prod");

        stored.clear();
        stored.add(new UserGroup(TENANT, "RH", "Ancien", "idp-ici", Set.of("alice")));
        var updated = artifacts.plan(entry(new UserGroupDoc("RH", "Nouveau", "idp-bundle")), Map.of(), TENANT);
        assertThat(updated.action()).isEqualTo(PlanAction.UPDATE);
        assertThat(updated.reason()).contains("label updated").contains("idp-ici").contains("idp-bundle");

        assertThat(artifacts.apply(entry(new UserGroupDoc("RH", "Nouveau", "idp-bundle")), PlanAction.UPDATE, Map.of()))
                .isEqualTo("label updated (members and identity-provider group kept)");
        verify(groups).update("RH", "Nouveau", "idp-ici");
    }

    @Test
    void aMissingParameterOrAnInvalidGroupIsBlockedAndNothingIsWritten() {
        var missing = artifacts.plan(entry(new UserGroupDoc("RH", "Ressources", "{{IDP}}")), Map.of(), TENANT);
        var invalid = artifacts.plan(entry(new UserGroupDoc("rh", "Ressources", null)), Map.of(), TENANT);

        assertThat(missing.action()).isEqualTo(PlanAction.BLOCKED);
        assertThat(missing.reason()).contains("IDP");
        assertThat(invalid.action()).isEqualTo(PlanAction.BLOCKED);
        assertThat(invalid.reason()).contains("code");
        verify(groups, never()).create(any(), any(), any());
        verify(groups, never()).update(any(), any(), any());
    }
}
