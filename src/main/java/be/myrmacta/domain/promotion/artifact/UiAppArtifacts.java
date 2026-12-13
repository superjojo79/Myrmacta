package be.myrmacta.domain.promotion.artifact;

import be.myrmacta.domain.promotion.model.ArtifactType;
import be.myrmacta.domain.promotion.model.BundleEntry;
import be.myrmacta.domain.promotion.model.InvalidBundleException;
import be.myrmacta.domain.promotion.model.PlanAction;
import be.myrmacta.domain.promotion.model.PlanEntry;
import be.myrmacta.domain.promotion.model.UiAppFiles;
import be.myrmacta.domain.promotion.model.UiAppSnapshot;
import be.myrmacta.domain.promotion.model.doc.ConfigDocs.UiAppDoc;
import be.myrmacta.domain.promotion.port.out.ArtifactCodec;
import be.myrmacta.domain.promotion.port.out.UiAppRepository;
import be.myrmacta.domain.promotion.port.out.UiValidator;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Interface applicative (arborescence {@code ui/}) dans un bundle : une seule entrée de clé {@code app}, remplacée en bloc. Rien n'est
 * écrit sans validateur en service ni sans que l'interface soit valide (échec fermé), et l'application revalide, car le plan peut
 * dater.
 */
public final class UiAppArtifacts {

    public static final String KEY = "app";

    private final String tenantId;
    private final ArtifactCodec codec;
    private final UiAppRepository repository;
    private final UiValidator validator;
    private final Supplier<Instant> clock;

    public UiAppArtifacts(String tenantId, ArtifactCodec codec, UiAppRepository repository, UiValidator validator, Supplier<Instant> clock) {
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId");
        this.codec = Objects.requireNonNull(codec, "codec");
        this.repository = Objects.requireNonNull(repository, "repository");
        this.validator = Objects.requireNonNull(validator, "validator");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public List<BundleEntry> export() {
        return repository.find(tenantId)
                .map(app -> List.of(new BundleEntry(ArtifactType.UI_APP, KEY, codec.encode(new UiAppDoc(app.files())))))
                .orElse(List.of());
    }

    /**
     * @param context configuration actuelle, lue seulement si un validateur est en service ; @param incoming entrées du bundle qui seront
     *     appliquées, préparées : l'interface est validée contre l'état résultant
     */
    public PlanEntry plan(BundleEntry entry, Supplier<List<BundleEntry>> context, List<BundleEntry> incoming) {
        UiAppDoc doc = decode(entry);
        UiValidator.Result result;
        if (!validator.available()) {
            result = UiValidator.Result.unavailable();
        } else {
            try {
                result = validator.validate(UiValidationInput.assemble(context.get(), incoming, doc.files()));
            } catch (InvalidBundleException e) {
                return blocked(entry, e.getMessage());
            } catch (RuntimeException e) {
                return blocked(entry, "the configuration of this instance could not be read to validate the interface");
            }
        }
        if (!result.available()) {
            return blocked(entry, "no interface validator is in service on this instance: the interface is not imported");
        }
        if (!result.isValid()) {
            return blocked(entry, String.join("; ", result.errors()));
        }
        Optional<UiAppSnapshot> current = repository.find(tenantId);
        PlanEntry planned;
        if (current.isEmpty()) {
            planned = new PlanEntry(entry.type(), entry.key(), PlanAction.CREATE, "interface of " + doc.files().size() + " files");
        } else if (current.get().sha256().equals(UiAppFiles.fingerprint(doc.files()))) {
            planned = new PlanEntry(entry.type(), entry.key(), PlanAction.UNCHANGED, "");
        } else {
            planned = new PlanEntry(entry.type(), entry.key(), PlanAction.UPDATE,
                    "replaces the interface of this instance (version " + current.get().version() + ")");
        }
        return PromotionSupport.warn(planned, String.join("; ", result.warnings()));
    }

    public String apply(String actorId, BundleEntry entry, PlanAction action, Supplier<List<BundleEntry>> context) {
        UiAppDoc doc = decode(entry);
        UiValidator.Result result = validator.available()
                ? validator.validate(UiValidationInput.assemble(context.get(), List.of(), doc.files()))
                : UiValidator.Result.unavailable();
        if (!result.isValid()) {
            throw new IllegalStateException(result.available()
                    ? "the interface is no longer valid"
                    : "no interface validator is in service on this instance");
        }
        UiAppSnapshot saved = repository.replace(tenantId, doc.files(), UiAppFiles.fingerprint(doc.files()), actorId, clock.get());
        return (action == PlanAction.CREATE ? "created" : "updated") + " (version " + saved.version() + ")";
    }

    private UiAppDoc decode(BundleEntry entry) {
        if (!KEY.equals(entry.key())) {
            throw new InvalidBundleException(entry.type() + " key must be '" + KEY + "'");
        }
        return PromotionSupport.decode(codec, entry, UiAppDoc.class);
    }

    private static PlanEntry blocked(BundleEntry entry, String reason) {
        return new PlanEntry(entry.type(), entry.key(), PlanAction.BLOCKED, PromotionSupport.cap(reason));
    }
}
