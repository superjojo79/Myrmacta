package be.myrmacta.domain.promotion.artifact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.DossierStatus;
import be.myrmacta.domain.parcours.model.Parcours;
import be.myrmacta.domain.parcours.model.ParcoursDefinition;
import be.myrmacta.domain.parcours.port.in.ManageParcoursUseCase;
import be.myrmacta.domain.parcours.port.out.ParcoursRepository;
import be.myrmacta.domain.promotion.model.ArtifactType;
import be.myrmacta.domain.promotion.model.BundleEntry;
import be.myrmacta.domain.promotion.model.InvalidBundleException;
import be.myrmacta.domain.promotion.model.PlanAction;
import be.myrmacta.domain.promotion.model.PlanEntry;
import be.myrmacta.domain.promotion.model.doc.ConfigDocs.ParcoursDoc;
import be.myrmacta.domain.workflow.model.StatusOutcome;
import be.myrmacta.domain.workflow.model.WorkflowStatusDefinition;
import be.myrmacta.domain.workflow.port.out.WorkflowDeploymentPort;
import be.myrmacta.infrastructure.promotion.JsonArtifactCodec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ParcoursArtifactsTest {

    /** Analyse vide : ces tests ne portent pas sur le contenu des requêtes (#315). */
    private static final be.myrmacta.domain.parcours.port.out.ConnectorRequestParser PARSER =
            expression -> new be.myrmacta.domain.parcours.model.RequestNode.Obj(java.util.List.of());

    private static final String T = "t1";
    private static final Instant T0 = Instant.parse("2026-12-01T10:00:00Z");
    private static final Instant T1 = Instant.parse("2026-12-02T10:00:00Z");
    private static final AccessContext.User ADMIN = AccessContext.user("alice", Set.of("WORKFLOW_ADMIN"));
    private static final JsonArtifactCodec CODEC = new JsonArtifactCodec();

    private static ParcoursDefinition definition(String status) {
        return new ParcoursDefinition(
                List.of(new WorkflowStatusDefinition("OUVERT", "Ouvert", true, StatusOutcome.NONE),
                        new WorkflowStatusDefinition("VALIDE", "Validé", false, StatusOutcome.COMPLETED)),
                List.of(DossierStatus.OUVERT, DossierStatus.EN_COURS),
                DossierStatus.EN_COURS,
                List.of(new ParcoursDefinition.Step("fin", "Fin", ParcoursDefinition.Kind.SET_WORKFLOW_STATUS,
                        Map.of("targetWorkflowStatus", status), null, null, null)));
    }

    private final ParcoursRepository repo = mock(ParcoursRepository.class);
    private final ManageParcoursUseCase manage = mock(ManageParcoursUseCase.class);
    private final WorkflowDeploymentPort deployment = mock(WorkflowDeploymentPort.class);
    private ParcoursArtifacts artifacts;

    @BeforeEach
    void setUp() {
        artifacts = new ParcoursArtifacts(T, CODEC, repo, manage, deployment, PARSER);
        when(deployment.findDeployedXml(any(), any())).thenReturn(Optional.empty());
    }

    private static Parcours stored(String key, String label, ParcoursDefinition def, int version, Instant updated,
            Instant compiled, String sha) {
        return new Parcours(UUID.randomUUID(), T, key, label, def, version, "c", "c", T0, updated, compiled, sha);
    }

    private static BundleEntry entry(String key, String label, ParcoursDefinition def, Boolean inSync) {
        return new BundleEntry(ArtifactType.PARCOURS, key, CODEC.encode(new ParcoursDoc(key, label, def, inSync)));
    }

    private ParcoursDoc decode(BundleEntry e) {
        return CODEC.decode(e.content(), ParcoursDoc.class);
    }

    @Test
    void constructeurRefuseLesNuls() {
        assertThatThrownBy(() -> new ParcoursArtifacts(null, CODEC, repo, manage, deployment, PARSER)).hasMessage("tenantId");
        assertThatThrownBy(() -> new ParcoursArtifacts(T, null, repo, manage, deployment, PARSER)).hasMessage("codec");
        assertThatThrownBy(() -> new ParcoursArtifacts(T, CODEC, null, manage, deployment, PARSER)).hasMessage("parcours");
        assertThatThrownBy(() -> new ParcoursArtifacts(T, CODEC, repo, null, deployment, PARSER)).hasMessage("manage");
        assertThatThrownBy(() -> new ParcoursArtifacts(T, CODEC, repo, manage, null, PARSER)).hasMessage("deployment");
    }

    @Test
    void exportTrieParCleEtNoteLaSynchronisation() {
        String xml = "<bpmn/>";
        String sha = BundleEntry.sha256(xml.getBytes(StandardCharsets.UTF_8));
        Parcours inSync = stored("beta", "B", definition("VALIDE"), 1, T0, T1, sha);
        Parcours neverCompiled = stored("alpha", "A", definition("VALIDE"), 1, T0, null, null);
        Parcours noSha = stored("delta", "D", definition("VALIDE"), 1, T0, T1, null);
        Parcours editedAfter = stored("gamma", "G", definition("VALIDE"), 1, T1.plusSeconds(1), T1, sha);
        Parcours sameInstant = stored("epsilon", "E", definition("VALIDE"), 1, T1, T1, sha);
        Parcours otherXml = stored("zeta", "Z", definition("VALIDE"), 1, T0, T1, "autre");
        Parcours notDeployed = stored("eta", "H", definition("VALIDE"), 1, T0, T1, sha);
        when(repo.list(T)).thenReturn(List.of(inSync, neverCompiled, noSha, editedAfter, sameInstant, otherXml, notDeployed));
        for (String k : new String[] {"beta", "gamma", "epsilon", "zeta"}) {
            when(deployment.findDeployedXml(T, k)).thenReturn(Optional.of(xml.getBytes(StandardCharsets.UTF_8)));
        }

        List<BundleEntry> out = artifacts.export();

        assertThat(out).extracting(BundleEntry::key)
                .containsExactly("alpha", "beta", "delta", "epsilon", "eta", "gamma", "zeta");
        assertThat(out).allMatch(e -> e.type() == ArtifactType.PARCOURS);
        Map<String, Boolean> flags = new java.util.HashMap<>();
        out.forEach(e -> flags.put(e.key(), decode(e).inSync()));
        assertThat(flags).containsEntry("beta", true).containsEntry("alpha", false).containsEntry("delta", false)
                .containsEntry("gamma", false).containsEntry("epsilon", true).containsEntry("zeta", false)
                .containsEntry("eta", false);
        assertThat(decode(out.get(1)).label()).isEqualTo("B");
        assertThat(decode(out.get(1)).definition()).isEqualTo(definition("VALIDE"));
    }

    @Test
    void planCreeQuandAbsent() {
        when(repo.findByKey(T, "sinistre")).thenReturn(Optional.empty());
        PlanEntry p = artifacts.plan(entry("sinistre", "S", definition("VALIDE"), true));
        assertThat(p.action()).isEqualTo(PlanAction.CREATE);
        assertThat(p.reason()).isEqualTo("definition saved, not compiled");
        assertThat(p.type()).isEqualTo(ArtifactType.PARCOURS);
        assertThat(p.key()).isEqualTo("sinistre");
    }

    @Test
    void planInchangeSiMemeDefinitionIndependammentDuRepere() {
        when(repo.findByKey(T, "sinistre"))
                .thenReturn(Optional.of(stored("sinistre", "S", definition("VALIDE"), 4, T0, null, null)));
        PlanEntry p = artifacts.plan(entry("sinistre", "S", definition("VALIDE"), true));
        assertThat(p.action()).isEqualTo(PlanAction.UNCHANGED);
        assertThat(p.reason()).isEmpty();
    }

    @Test
    void planMetAJourSiLibelleOuDefinitionDiffere() {
        when(repo.findByKey(T, "sinistre"))
                .thenReturn(Optional.of(stored("sinistre", "S", definition("VALIDE"), 4, T0, null, null)));
        PlanEntry label = artifacts.plan(entry("sinistre", "Autre", definition("VALIDE"), null));
        assertThat(label.action()).isEqualTo(PlanAction.UPDATE);
        assertThat(label.reason()).isEqualTo("replaces the definition of this instance (version 4), not compiled");
        assertThat(artifacts.plan(entry("sinistre", "S", definition("OUVERT"), null)).action()).isEqualTo(PlanAction.UPDATE);
    }

    @Test
    void planAvertitSiLaSourceEtaitDesynchronisee() {
        when(repo.findByKey(T, "sinistre")).thenReturn(Optional.empty());
        PlanEntry p = artifacts.plan(entry("sinistre", "S", definition("VALIDE"), false));
        assertThat(p.action()).isEqualTo(PlanAction.CREATE);
        assertThat(p.reason()).startsWith(PromotionSupport.WARNING + "on the source, this definition changed after its last "
                + "compilation or its deployed process is not that compilation").contains(" | definition saved, not compiled");
        assertThat(artifacts.plan(entry("sinistre", "S", definition("VALIDE"), null)).reason())
                .doesNotContain("WARNING");
    }

    @Test
    void planBloqueUneDefinitionNonCompilable() {
        PlanEntry p = artifacts.plan(entry("Bad", "S", definition("VALIDE"), true));
        assertThat(p.action()).isEqualTo(PlanAction.BLOCKED);
        assertThat(p.reason()).isNotBlank();
    }

    /**
     * Relecture #315 (N3) — une requête de connecteur imbriquée à saturation (lettre morte potentielle) est refusée
     * proprement par le plan d'import : l'entrée est bloquée avec un message borné, l'import ne tombe pas en erreur.
     */
    @Test
    void planBloqueUneRequeteTropImbriqueeSansErreur() {
        be.myrmacta.domain.parcours.port.out.ConnectorRequestParser realParser =
                new be.myrmacta.infrastructure.expression.JsonataConnectorRequestParser(
                        new be.myrmacta.infrastructure.expression.JsonataExpressionEngine(
                                be.myrmacta.domain.expression.model.ExpressionLimits.DEFAULTS, java.time.Clock.systemUTC()));
        ParcoursArtifacts withRealParser = new ParcoursArtifacts(T, CODEC, repo, manage, deployment, realParser);
        ParcoursDefinition bomb = new ParcoursDefinition(
                List.of(new WorkflowStatusDefinition("OUVERT", "Ouvert", true, StatusOutcome.NONE),
                        new WorkflowStatusDefinition("VALIDE", "Validé", false, StatusOutcome.COMPLETED)),
                List.of(DossierStatus.OUVERT, DossierStatus.EN_COURS),
                DossierStatus.EN_COURS,
                List.of(new ParcoursDefinition.Step("appel", "Appel", ParcoursDefinition.Kind.CONNECTOR,
                        Map.of("connectorInstanceId", "crm", "connectorRequest", "[".repeat(999) + "]".repeat(999)),
                        null, null, null)));
        PlanEntry p = withRealParser.plan(entry("sinistre", "S", bomb, true));
        assertThat(p.action()).isEqualTo(PlanAction.BLOCKED);
        assertThat(p.reason()).contains("too complex");
    }

    @Test
    void planRefuseUnFichierDontLeNomDiffereDeLaCle() {
        BundleEntry wrong = new BundleEntry(ArtifactType.PARCOURS, "autre",
                CODEC.encode(new ParcoursDoc("sinistre", "S", definition("VALIDE"), true)));
        assertThatThrownBy(() -> artifacts.plan(wrong)).isInstanceOf(InvalidBundleException.class);
        BundleEntry garbage = new BundleEntry(ArtifactType.PARCOURS, "sinistre", "pas du json".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> artifacts.plan(garbage)).isInstanceOf(InvalidBundleException.class)
                .hasMessageContaining("PARCOURS 'sinistre'");
    }

    @Test
    void applyCreeSansVersionAttendue() {
        when(manage.save(any(), any())).thenReturn(stored("sinistre", "S", definition("VALIDE"), 1, T0, null, null));
        String msg = artifacts.apply(ADMIN, entry("sinistre", "S", definition("VALIDE"), true), PlanAction.CREATE);
        assertThat(msg).isEqualTo("created (version 1), not compiled");
        ArgumentCaptor<ManageParcoursUseCase.SaveCommand> cmd = ArgumentCaptor.forClass(ManageParcoursUseCase.SaveCommand.class);
        verify(manage).save(any(), cmd.capture());
        assertThat(cmd.getValue().key()).isEqualTo("sinistre");
        assertThat(cmd.getValue().label()).isEqualTo("S");
        assertThat(cmd.getValue().definition()).isEqualTo(definition("VALIDE"));
        assertThat(cmd.getValue().expectedVersion()).isNull();
    }

    @Test
    void applyMetAJourAvecLaVersionCourante() {
        when(repo.findByKey(T, "sinistre"))
                .thenReturn(Optional.of(stored("sinistre", "S", definition("VALIDE"), 4, T0, null, null)));
        when(manage.save(any(), any())).thenReturn(stored("sinistre", "S", definition("OUVERT"), 5, T0, null, null));
        String msg = artifacts.apply(ADMIN, entry("sinistre", "S", definition("OUVERT"), true), PlanAction.UPDATE);
        assertThat(msg).isEqualTo("updated (version 5), not compiled");
        ArgumentCaptor<ManageParcoursUseCase.SaveCommand> cmd = ArgumentCaptor.forClass(ManageParcoursUseCase.SaveCommand.class);
        verify(manage).save(any(), cmd.capture());
        assertThat(cmd.getValue().expectedVersion()).isEqualTo(4);
    }
}
