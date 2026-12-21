package be.myrmacta.domain.promotion.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.dossier.TenantAdminGuard;
import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.AccessDeniedException;
import be.myrmacta.domain.overlay.model.OverlayLimits;
import be.myrmacta.domain.overlay.model.OverlayManifest;
import be.myrmacta.domain.overlay.port.out.OverlayRuntimePort;
import be.myrmacta.domain.promotion.model.ConfigurationBundle;
import be.myrmacta.domain.promotion.model.ImportPlan;
import be.myrmacta.domain.promotion.model.ImportReport;
import be.myrmacta.domain.promotion.model.OverlayRequirement;
import be.myrmacta.domain.promotion.model.OverlayRequirementException;
import be.myrmacta.domain.promotion.port.in.ImportConfigurationUseCase;
import be.myrmacta.domain.promotion.port.in.ImportConfigurationUseCase.Channel;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** §163 (D-OVERLAY-REQUIRES) — l'import refuse net un bundle dont un overlay requis manque ou n'est pas dans la version voulue. */
class OverlayCheckedImportUseCaseImplTest {

    private static final AccessContext.User ADMIN = AccessContext.user("admin", Set.of("TENANT_ADMIN"));
    private static final AccessContext.User USER = AccessContext.user("someone", Set.of());
    private static final Instant T = Instant.parse("2026-12-21T10:00:00Z");

    private final OverlayRuntimePort overlays = mock(OverlayRuntimePort.class);
    private final ImportConfigurationUseCase delegate = mock(ImportConfigurationUseCase.class);
    private final be.myrmacta.domain.promotion.port.out.OverlayReferenceExtractor references =
            mock(be.myrmacta.domain.promotion.port.out.OverlayReferenceExtractor.class);
    private final OverlayCheckedImportUseCaseImpl useCase = new OverlayCheckedImportUseCaseImpl(new TenantAdminGuard(), overlays, references, delegate);

    private static ConfigurationBundle requiring(OverlayRequirement... required) {
        return new ConfigurationBundle(5, T, "flavor", "", List.of(), List.of(required));
    }

    private static OverlayManifest installed(String id, String version) {
        return new OverlayManifest(id, version, 1, "key-1", "0".repeat(64), "", OverlayLimits.DEFAULTS);
    }

    @Test
    void aBundleWithoutRequirementPassesWithoutTouchingTheOverlays() {
        ConfigurationBundle bundle = requiring();
        ImportPlan plan = new ImportPlan("sha", 5, "", List.of());
        when(delegate.plan(ADMIN, bundle, Map.of(), Channel.ADMIN)).thenReturn(plan);

        assertThat(useCase.plan(ADMIN, bundle, Map.of(), Channel.ADMIN)).isSameAs(plan);
        verifyNoInteractions(overlays);
    }

    @Test
    void anInstalledOverlayInTheRangeLetsThePlanAndTheApplicationThrough() {
        ConfigurationBundle bundle = requiring(new OverlayRequirement("zip-reader", ">=1.0.0 <2.0.0"));
        when(overlays.manifest("zip-reader")).thenReturn(Optional.of(installed("zip-reader", "1.4.0")));
        ImportReport report = new ImportReport("sha", T, List.of());
        when(delegate.apply(ADMIN, bundle, Map.of(), Map.of(), "sha", Channel.ADMIN)).thenReturn(report);

        useCase.plan(ADMIN, bundle, Map.of(), Channel.ADMIN);
        assertThat(useCase.apply(ADMIN, bundle, Map.of(), Map.of(), "sha", Channel.ADMIN)).isSameAs(report);
        verify(delegate).plan(ADMIN, bundle, Map.of(), Channel.ADMIN);
    }

    @Test
    void aMissingOverlayRefusesThePlanAndTheApplicationBeforeAnythingIsDelegated() {
        ConfigurationBundle bundle = requiring(new OverlayRequirement("zip-reader", ">=1.0.0"));
        when(overlays.manifest(any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.plan(ADMIN, bundle, Map.of(), Channel.ADMIN))
                .isInstanceOf(OverlayRequirementException.class).hasMessageContaining("'zip-reader' (>=1.0.0) is not installed");
        assertThatThrownBy(() -> useCase.apply(ADMIN, bundle, Map.of(), Map.of(), null, Channel.ADMIN))
                .isInstanceOf(OverlayRequirementException.class);
        assertThatThrownBy(() -> useCase.apply(ADMIN, bundle, Map.of(), Map.of(), null, Channel.MCP))
                .isInstanceOf(OverlayRequirementException.class);
        verifyNoInteractions(delegate);
    }

    @Test
    void aVersionOutsideTheRangeIsRefusedAndEveryProblemIsReported() {
        ConfigurationBundle bundle = requiring(new OverlayRequirement("zip-reader", ">=2.0.0"), new OverlayRequirement("ocr", ">=1.0.0"),
                new OverlayRequirement("fine", "=1.0.0"));
        when(overlays.manifest("zip-reader")).thenReturn(Optional.of(installed("zip-reader", "1.9.9")));
        when(overlays.manifest("ocr")).thenReturn(Optional.empty());
        when(overlays.manifest("fine")).thenReturn(Optional.of(installed("fine", "1.0.0")));

        assertThatThrownBy(() -> useCase.plan(ADMIN, bundle, Map.of(), Channel.ADMIN))
                .isInstanceOfSatisfying(OverlayRequirementException.class, e -> assertThat(e.problems()).containsExactly(
                        "overlay 'zip-reader' needs >=2.0.0, installed 1.9.9", "overlay 'ocr' (>=1.0.0) is not installed"));
        verifyNoInteractions(delegate);
    }

    @Test
    void aPreReleaseOverlayDoesNotSatisfyTheRequirement() {
        ConfigurationBundle bundle = requiring(new OverlayRequirement("zip-reader", ">=1.0.0"));
        when(overlays.manifest("zip-reader")).thenReturn(Optional.of(installed("zip-reader", "2.0.0-rc.1")));
        assertThatThrownBy(() -> useCase.plan(ADMIN, bundle, Map.of(), Channel.ADMIN)).isInstanceOf(OverlayRequirementException.class);
    }

    @Test
    void aNonAdministratorLearnsNothingAboutTheInstalledOverlays() {
        ConfigurationBundle bundle = requiring(new OverlayRequirement("zip-reader", ">=1.0.0"));
        assertThatThrownBy(() -> useCase.plan(USER, bundle, Map.of(), Channel.ADMIN)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> useCase.apply(USER, bundle, Map.of(), Map.of(), null, Channel.ADMIN))
                .isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(overlays, delegate);
    }

    @Test
    void theJournalIsReadThroughWithoutCheck() {
        useCase.recentImports(ADMIN, 5);
        verify(delegate).recentImports(ADMIN, 5);
        verifyNoInteractions(overlays);
    }

    private static ConfigurationBundle withBpmn(OverlayRequirement... required) {
        return new ConfigurationBundle(5, T, "flavor", "", List.of(new be.myrmacta.domain.promotion.model.BundleEntry(
                be.myrmacta.domain.promotion.model.ArtifactType.BPMN, "flow", "<bpmn/>".getBytes(java.nio.charset.StandardCharsets.UTF_8))),
                List.of(required));
    }

    @Test
    void aBpmnThatCallsAnOverlayTheBundleDoesNotDeclareIsRefused() {
        ConfigurationBundle bundle = withBpmn(new OverlayRequirement("other", ">=1.0.0"));
        when(overlays.manifest("other")).thenReturn(Optional.of(installed("other", "1.0.0")));
        when(references.fromBpmn(any())).thenReturn(Set.of("zip-reader"));

        assertThatThrownBy(() -> useCase.plan(ADMIN, bundle, Map.of(), Channel.ADMIN))
                .isInstanceOfSatisfying(OverlayRequirementException.class, e -> assertThat(e.problems()).containsExactly(
                        "BPMN 'flow' calls overlay 'zip-reader', which the bundle does not declare in requires.overlays"));
        verifyNoInteractions(delegate);
    }

    @Test
    void aBpmnThatCallsADeclaredInstalledOverlayPasses() {
        ConfigurationBundle bundle = withBpmn(new OverlayRequirement("zip-reader", ">=1.0.0"));
        when(overlays.manifest("zip-reader")).thenReturn(Optional.of(installed("zip-reader", "1.0.0")));
        when(references.fromBpmn(any())).thenReturn(Set.of("zip-reader"));
        useCase.plan(ADMIN, bundle, Map.of(), Channel.ADMIN);
        verify(delegate).plan(ADMIN, bundle, Map.of(), Channel.ADMIN);
    }
}
