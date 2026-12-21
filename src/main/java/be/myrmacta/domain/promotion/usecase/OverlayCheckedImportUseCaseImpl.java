package be.myrmacta.domain.promotion.usecase;

import be.myrmacta.domain.dossier.TenantAdminGuard;
import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.overlay.model.OverlayManifest;
import be.myrmacta.domain.overlay.port.out.OverlayRuntimePort;
import be.myrmacta.domain.promotion.model.ArtifactType;
import be.myrmacta.domain.promotion.model.BundleEntry;
import be.myrmacta.domain.promotion.model.ConfigImportRecord;
import be.myrmacta.domain.promotion.model.ConfigurationBundle;
import be.myrmacta.domain.promotion.model.ImportPlan;
import be.myrmacta.domain.promotion.model.ImportReport;
import be.myrmacta.domain.promotion.model.OverlayRequirement;
import be.myrmacta.domain.promotion.model.OverlayRequirementException;
import be.myrmacta.domain.promotion.port.in.ImportConfigurationUseCase;
import be.myrmacta.domain.promotion.port.out.OverlayReferenceExtractor;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * §163 (D-OVERLAY-REQUIRES) — refuse, avant tout plan et toute écriture, un bundle dont les overlays requis ne sont pas tous
 * installés dans une version admise. « Installé » vaut « de confiance » : le runtime ne charge que des paquets dont la signature
 * vient d'une clé de confiance non révoquée, de l'empreinte non révoquée (un overlay révoqué ou désactivé est donc absent).
 * Le droit d'administration est contrôlé d'abord : un non-administrateur n'apprend pas ce que l'instance a installé.
 */
public final class OverlayCheckedImportUseCaseImpl implements ImportConfigurationUseCase {

    private final TenantAdminGuard guard;
    private final OverlayRuntimePort overlays;
    private final OverlayReferenceExtractor references;
    private final ImportConfigurationUseCase delegate;

    public OverlayCheckedImportUseCaseImpl(
            TenantAdminGuard guard, OverlayRuntimePort overlays, OverlayReferenceExtractor references, ImportConfigurationUseCase delegate) {
        this.references = Objects.requireNonNull(references, "references");
        this.guard = Objects.requireNonNull(guard, "guard");
        this.overlays = Objects.requireNonNull(overlays, "overlays");
        this.delegate = Objects.requireNonNull(delegate, "delegate");
    }

    @Override
    public ImportPlan plan(AccessContext.User actor, ConfigurationBundle bundle, Map<String, String> parameters, Channel channel) {
        requireOverlays(actor, bundle);
        return delegate.plan(actor, bundle, parameters, channel);
    }

    @Override
    public ImportReport apply(
            AccessContext.User actor,
            ConfigurationBundle bundle,
            Map<String, Map<String, String>> secrets,
            Map<String, String> parameters,
            String expectedBundleSha256,
            Channel channel) {
        requireOverlays(actor, bundle);
        return delegate.apply(actor, bundle, secrets, parameters, expectedBundleSha256, channel);
    }

    @Override
    public List<ConfigImportRecord> recentImports(AccessContext.User actor, int limit) {
        return delegate.recentImports(actor, limit);
    }

    private void requireOverlays(AccessContext.User actor, ConfigurationBundle bundle) {
        guard.requireTenantAdminOrApiService(actor);
        Objects.requireNonNull(bundle, "bundle");
        List<String> problems = new ArrayList<>();
        for (OverlayRequirement required : bundle.requiredOverlays()) {
            Optional<OverlayManifest> installed = overlays.manifest(required.id());
            if (installed.isEmpty()) {
                problems.add("overlay '" + required.id() + "' (" + required.range() + ") is not installed");
            } else if (!required.accepts(installed.get().version())) {
                problems.add("overlay '" + required.id() + "' needs " + required.range() + ", installed " + installed.get().version());
            }
        }
        // Un BPMN du bundle n'appelle que des overlays que le bundle déclare : sinon la flavor dépend de quelque chose qu'elle ne dit pas
        Set<String> declared = bundle.requiredOverlays().stream().map(OverlayRequirement::id).collect(Collectors.toSet());
        for (BundleEntry entry : bundle.of(ArtifactType.BPMN)) {
            for (String id : references.fromBpmn(entry.content())) {
                if (!declared.contains(id)) {
                    problems.add("BPMN '" + entry.key() + "' calls overlay '" + id + "', which the bundle does not declare in requires.overlays");
                }
            }
        }
        if (!problems.isEmpty()) {
            throw new OverlayRequirementException(problems);
        }
    }
}
