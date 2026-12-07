package be.myrmacta.domain.promotion.artifact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.deadline.model.DayCount;
import be.myrmacta.domain.deadline.model.DeadlineSetting;
import be.myrmacta.domain.deadline.port.in.ManageDeadlineUseCase;
import be.myrmacta.domain.deadline.port.out.TenantCalendarRepository;
import be.myrmacta.domain.dossier.model.DossierType;
import be.myrmacta.domain.dossier.model.FieldDefinition;
import be.myrmacta.domain.dossier.model.FieldType;
import be.myrmacta.domain.dossier.port.out.DossierTypeRepository;
import be.myrmacta.domain.mailroom.model.ReplyWorkflowSetting;
import be.myrmacta.domain.mailroom.model.ReplyWorkflowSetting.Mode;
import be.myrmacta.domain.mailroom.port.in.ManageReplyWorkflowUseCase;
import be.myrmacta.domain.promotion.model.ArtifactType;
import be.myrmacta.domain.promotion.model.BundleEntry;
import be.myrmacta.domain.promotion.model.ConfigurationBundle;
import be.myrmacta.domain.promotion.model.InvalidBundleException;
import be.myrmacta.domain.promotion.model.PlanAction;
import be.myrmacta.domain.promotion.model.PlanEntry;
import be.myrmacta.domain.promotion.model.doc.ConfigDocs.DeadlineDoc;
import be.myrmacta.domain.promotion.model.doc.ConfigDocs.DossierTypeDoc;
import be.myrmacta.domain.promotion.model.doc.ConfigDocs.ReplyWorkflowDoc;
import be.myrmacta.domain.workflow.port.out.WorkflowTypeConfigRepository;
import be.myrmacta.infrastructure.promotion.JsonArtifactCodec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * TODO §117 (D-PROMO-TYPE-SETTINGS) — workflow « réponse » et échéance : refus quand une dépendance manque, et application
 * fidèle au plan. Le calendrier invalide dit pourquoi.
 */
class TypeSettingsArtifactsTest {

    private static final String TENANT = "tenant_dev";
    private static final JsonArtifactCodec CODEC = new JsonArtifactCodec();

    private DossierTypeRepository types;
    private WorkflowTypeConfigRepository workflowConfigs;
    private ManageReplyWorkflowUseCase replyWorkflows;
    private ManageDeadlineUseCase deadlines;
    private TenantCalendarRepository calendars;
    private TypeSettingsArtifacts artifacts;

    @BeforeEach
    void setUp() {
        types = Mockito.mock(DossierTypeRepository.class);
        workflowConfigs = Mockito.mock(WorkflowTypeConfigRepository.class);
        replyWorkflows = Mockito.mock(ManageReplyWorkflowUseCase.class);
        deadlines = Mockito.mock(ManageDeadlineUseCase.class);
        calendars = Mockito.mock(TenantCalendarRepository.class);
        when(types.findByCode(any(), any())).thenReturn(Optional.empty());
        when(types.findAll(TENANT)).thenReturn(List.of());
        when(workflowConfigs.findByWorkflowKey(any(), any())).thenReturn(Optional.empty());
        when(replyWorkflows.get(any())).thenReturn(Optional.empty());
        when(deadlines.get(any())).thenReturn(Optional.empty());
        when(calendars.find(any())).thenReturn(Optional.empty());
        artifacts = new TypeSettingsArtifacts(TENANT, CODEC, types, workflowConfigs, replyWorkflows, deadlines, calendars);
    }

    @Test
    void exportWritesTheReplyWorkflowAndTheDeadlineOfEachType_thenTheCalendar() {
        when(types.findAll(TENANT)).thenReturn(List.of(type("B"), type("A", field("echeance", FieldType.DATE))));
        when(replyWorkflows.get("B")).thenReturn(Optional.of(replySetting("B", Mode.SUR_DOSSIER, "repondre", null)));
        when(deadlines.get("A")).thenReturn(Optional.of(new DeadlineSetting(TENANT, "A", "echeance", 3, "COMPTA")));

        List<BundleEntry> exported = artifacts.export();

        assertThat(exported).extracting(BundleEntry::type, BundleEntry::key).containsExactly(
                org.assertj.core.groups.Tuple.tuple(ArtifactType.REPLY_WORKFLOW, "B"),
                org.assertj.core.groups.Tuple.tuple(ArtifactType.DEADLINE, "A"),
                org.assertj.core.groups.Tuple.tuple(ArtifactType.CALENDAR, "tenant"));
        assertThat(exported.get(0).text()).contains("repondre");
        assertThat(exported.get(1).text()).contains("echeance").contains("COMPTA");
    }

    @Test
    void aReplyWorkflowIsBlockedWhenItIsInvalidOrADependencyIsMissing_andAppliedOtherwise() {
        var invalid = artifacts.planReplyWorkflow(reply("FACTURE", Mode.SUR_DOSSIER, "  ", null), Map.of());
        assertThat(invalid).isNotNull();
        assertThat(invalid.action()).isEqualTo(PlanAction.BLOCKED);
        assertThat(invalid.reason()).contains("workflowKey");

        BundleEntry forged = new BundleEntry(ArtifactType.REPLY_WORKFLOW, "AUTRE",
                CODEC.encode(new ReplyWorkflowDoc("FACTURE", Mode.SUR_DOSSIER, "repondre", null)));
        assertThatThrownBy(() -> artifacts.planReplyWorkflow(forged, Map.of()))
                .isInstanceOf(InvalidBundleException.class)
                .hasMessageContaining("agree");

        typeHere("FACTURE");
        var noConfig = artifacts.planReplyWorkflow(reply("FACTURE", Mode.SUR_DOSSIER, "repondre", null), Map.of());
        assertThat(noConfig.action()).isEqualTo(PlanAction.BLOCKED);
        assertThat(noConfig.reason()).contains("no workflow configuration").contains("repondre");

        var joined = artifacts.planReplyWorkflow(reply("FACTURE", Mode.SUR_DOSSIER, "repondre", null),
                Map.of(ArtifactType.WORKFLOW_CONFIG + "/repondre",
                        new PlanEntry(ArtifactType.WORKFLOW_CONFIG, "repondre", PlanAction.CREATE,
                                PromotionSupport.JOINED_TO_DRAFT + ", applied when it is published")));
        assertThat(joined.action()).isEqualTo(PlanAction.BLOCKED);
        assertThat(joined.reason()).contains("published");

        var missingChild = artifacts.planReplyWorkflow(reply("FACTURE", Mode.DOSSIER_ENFANT, "repondre", "ENFANT"),
                Map.of(ArtifactType.WORKFLOW_CONFIG + "/repondre",
                        new PlanEntry(ArtifactType.WORKFLOW_CONFIG, "repondre", PlanAction.CREATE, "")));
        assertThat(missingChild.action()).isEqualTo(PlanAction.BLOCKED);
        assertThat(missingChild.reason()).contains("child").contains("ENFANT");

        Map<String, PlanEntry> ready = new HashMap<>();
        ready.put(ArtifactType.WORKFLOW_CONFIG + "/repondre",
                new PlanEntry(ArtifactType.WORKFLOW_CONFIG, "repondre", PlanAction.CREATE, ""));
        assertThat(artifacts.planReplyWorkflow(reply("FACTURE", Mode.SUR_DOSSIER, "repondre", null), ready).action())
                .isEqualTo(PlanAction.CREATE);

        when(replyWorkflows.get("FACTURE")).thenReturn(Optional.of(replySetting("FACTURE", Mode.SUR_DOSSIER, "autre", null)));
        assertThat(artifacts.planReplyWorkflow(reply("FACTURE", Mode.SUR_DOSSIER, "repondre", null), ready).action())
                .isEqualTo(PlanAction.UPDATE);

        assertThat(artifacts.applyReplyWorkflow(reply("FACTURE", Mode.SUR_DOSSIER, "repondre", null), PlanAction.CREATE))
                .isEqualTo("created");
        assertThat(artifacts.applyReplyWorkflow(reply("FACTURE", Mode.SUR_DOSSIER, "repondre", null), PlanAction.UPDATE))
                .isEqualTo("updated");
        verify(replyWorkflows, Mockito.atLeastOnce()).set("FACTURE", Mode.SUR_DOSSIER, "repondre", null);
    }

    @Test
    void aDeadlineIsBlockedWithoutADateFieldOrAnApplicableGroup_andTheMessagesSayCreatedOrUpdated() {
        var invalid = artifacts.planDeadline(deadline("FACTURE", "  ", -1, null), bundle(), Map.of(), Set.of());
        assertThat(invalid).isNotNull();
        assertThat(invalid.action()).isEqualTo(PlanAction.BLOCKED);
        assertThat(invalid.reason()).contains("fieldName");

        BundleEntry forged = new BundleEntry(ArtifactType.DEADLINE, "AUTRE",
                CODEC.encode(new DeadlineDoc("FACTURE", "echeance", 1, null)));
        assertThatThrownBy(() -> artifacts.planDeadline(forged, bundle(), Map.of(), Set.of()))
                .isInstanceOf(InvalidBundleException.class)
                .hasMessageContaining("agree");

        var missingType = artifacts.planDeadline(deadline("FACTURE", "echeance", 1, null), bundle(), Map.of(), Set.of());
        assertThat(missingType.action()).isEqualTo(PlanAction.BLOCKED);
        assertThat(missingType.reason()).contains("dossier type 'FACTURE'");

        typeHere("FACTURE", field("libelle", FieldType.STRING));
        var notADate = artifacts.planDeadline(deadline("FACTURE", "libelle", 1, null), bundle(), Map.of(), Set.of());
        assertThat(notADate.action()).isEqualTo(PlanAction.BLOCKED);
        assertThat(notADate.reason()).contains("not a DATE field");

        typeHere("FACTURE", field("echeance", FieldType.DATE));
        var missingGroup = artifacts.planDeadline(deadline("FACTURE", "echeance", 2, "COMPTA"), bundle(), Map.of(), Set.of());
        assertThat(missingGroup.action()).isEqualTo(PlanAction.BLOCKED);
        assertThat(missingGroup.reason()).contains("COMPTA");

        var blockedGroup = artifacts.planDeadline(deadline("FACTURE", "echeance", 2, "COMPTA"), bundle(),
                Map.of(ArtifactType.USER_GROUP + "/COMPTA",
                        new PlanEntry(ArtifactType.USER_GROUP, "COMPTA", PlanAction.BLOCKED, "invalid")),
                Set.of());
        assertThat(blockedGroup.action()).isEqualTo(PlanAction.BLOCKED);

        assertThat(artifacts.planDeadline(deadline("FACTURE", "echeance", 2, "COMPTA"), bundle(), Map.of(), Set.of("COMPTA")).action())
                .isEqualTo(PlanAction.CREATE);
        DossierTypeDoc asImported = new DossierTypeDoc("FACTURE", "L", "wf", true, false,
                List.of(field("echeance", FieldType.DATE)), null, false, null, List.of());
        ConfigurationBundle withType = new ConfigurationBundle(2, Instant.parse("2026-10-01T09:00:00Z"), "recette", "t",
                List.of(new BundleEntry(ArtifactType.DOSSIER_TYPE, "FACTURE", CODEC.encode(asImported))));
        assertThat(artifacts.planDeadline(deadline("FACTURE", "echeance", 2, null), withType,
                Map.of(ArtifactType.DOSSIER_TYPE + "/FACTURE",
                        new PlanEntry(ArtifactType.DOSSIER_TYPE, "FACTURE", PlanAction.CREATE, "")),
                Set.of()).action()).isEqualTo(PlanAction.CREATE);

        when(deadlines.get("FACTURE")).thenReturn(Optional.of(new DeadlineSetting(TENANT, "FACTURE", "echeance", 9, null, DayCount.BUSINESS)));
        assertThat(artifacts.planDeadline(deadline("FACTURE", "echeance", 2, null), bundle(), Map.of(), Set.of()).action())
                .isEqualTo(PlanAction.UPDATE);

        assertThat(artifacts.applyDeadline(deadline("FACTURE", "echeance", 2, null), PlanAction.CREATE)).isEqualTo("created");
        assertThat(artifacts.applyDeadline(deadline("FACTURE", "echeance", 2, null), PlanAction.UPDATE)).isEqualTo("updated");
        verify(deadlines, Mockito.atLeastOnce()).set("FACTURE", "echeance", 2, null, DayCount.CALENDAR);
    }

    @Test
    void anInvalidCalendarIsBlockedWithTheParsersMessage() {
        PlanEntry plan = artifacts.planCalendar(new BundleEntry(ArtifactType.CALENDAR, "tenant", """
                {"zoneId":"Mars/Phobos","weekend":"SATURDAY_SUNDAY","entries":[],"sources":[]}
                """.getBytes(StandardCharsets.UTF_8)));

        assertThat(plan.action()).isEqualTo(PlanAction.BLOCKED);
        assertThat(plan.reason()).contains("unknown time zone").doesNotContain("invalid calendar");
    }

    private void typeHere(String code, FieldDefinition... fields) {
        when(types.findByCode(TENANT, code)).thenReturn(Optional.of(type(code, fields)));
    }

    private static DossierType type(String code, FieldDefinition... fields) {
        return new DossierType(UUID.randomUUID(), TENANT, code, "L", "wf", true, false, List.of(fields), null, false, null, "t", "t");
    }

    private static FieldDefinition field(String name, FieldType type) {
        return new FieldDefinition(name, name, type, false, null, null, null, false);
    }

    private static ReplyWorkflowSetting replySetting(String type, Mode mode, String workflow, String child) {
        return new ReplyWorkflowSetting(TENANT, type, mode, workflow, child);
    }

    private static BundleEntry reply(String type, Mode mode, String workflow, String child) {
        return new BundleEntry(ArtifactType.REPLY_WORKFLOW, type, CODEC.encode(new ReplyWorkflowDoc(type, mode, workflow, child)));
    }

    private static BundleEntry deadline(String type, String field, int days, String group) {
        return new BundleEntry(ArtifactType.DEADLINE, type, CODEC.encode(new DeadlineDoc(type, field, days, group)));
    }

    private static ConfigurationBundle bundle() {
        return new ConfigurationBundle(2, Instant.parse("2026-10-01T09:00:00Z"), "recette", "t", List.of());
    }
}
