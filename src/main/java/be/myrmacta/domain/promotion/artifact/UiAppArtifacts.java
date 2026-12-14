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
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Interfaces applicatives (arborescence {@code ui/}) dans un bundle : une entrée par interface, de clé son identifiant (celui de
 * {@code app.yaml}), chacune remplacée en bloc ; une interface absente du bundle reste en place. Rien n'est écrit sans validateur en
 * service ni sans que l'interface soit valide (échec fermé), et l'application revalide, car le plan peut dater.
 */
public final class UiAppArtifacts {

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
        return repository.list(tenantId).stream()
                .map(app -> new BundleEntry(ArtifactType.UI_APP, app.appId(), codec.encode(new UiAppDoc(app.files()))))
                .toList();
    }

    /**
     * @param context configuration actuelle, lue seulement si un validateur est en service ; @param incoming entrées du bundle qui seront
     *     appliquées, préparées : l'interface est validée contre l'état résultant
     */
    public PlanEntry plan(BundleEntry entry, Supplier<List<BundleEntry>> context, List<BundleEntry> incoming) {
        UiAppDoc doc;
        try {
            doc = decode(entry);
        } catch (InvalidBundleException e) {
            return blocked(entry, e.getMessage());
        }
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
        Optional<UiAppSnapshot> current = repository.find(tenantId, entry.key());
        String overflow = overflow(entry.key(), doc.files(), incoming);
        if (overflow != null) {
            return blocked(entry, overflow);
        }
        PlanEntry planned;
        if (current.isEmpty()) {
            planned = new PlanEntry(entry.type(), entry.key(), PlanAction.CREATE, "interface of " + doc.files().size() + " files");
        } else if (current.get().sha256().equals(UiAppFiles.fingerprint(doc.files()))) {
            planned = new PlanEntry(entry.type(), entry.key(), PlanAction.UNCHANGED, "");
        } else {
            planned = new PlanEntry(entry.type(), entry.key(), PlanAction.UPDATE,
                    "replaces the interface '" + entry.key() + "' (version " + current.get().version() + ")");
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
        String overflow = overflow(entry.key(), doc.files(), List.of());
        if (overflow != null) {
            throw new IllegalStateException(overflow);
        }
        UiAppSnapshot saved = repository.replace(tenantId, entry.key(), doc.files(), UiAppFiles.fingerprint(doc.files()), actorId, clock.get());
        return (action == PlanAction.CREATE ? "created" : "updated") + " (version " + saved.version() + ")";
    }

    /**
     * Le plafond d'interfaces et de volume de l'instance une fois ce bundle appliqué, ou {@code null} : s'ajoutent les interfaces que
     * le bundle a déjà planifiées ({@code incoming}), et celles qu'il remplace ne comptent pas deux fois.
     */
    private String overflow(String appId, Map<String, String> files, List<BundleEntry> incoming) {
        java.util.Set<String> ids = new java.util.HashSet<>();
        ids.add(appId);
        long bytes = UiAppFiles.encodedBytes(files);
        for (BundleEntry other : incoming) {
            if (other.type() == ArtifactType.UI_APP && ids.add(other.key())) {
                bytes += other.content().length;
            }
        }
        UiAppRepository.Usage others = repository.usageExcluding(tenantId, ids);
        if (others.apps() + ids.size() > UiAppFiles.MAX_APPS) {
            return "an instance holds at most " + UiAppFiles.MAX_APPS + " interfaces";
        }
        if (others.bytes() + bytes > UiAppFiles.MAX_INSTANCE_BYTES) {
            return "the interfaces of an instance hold at most " + UiAppFiles.MAX_INSTANCE_BYTES + " bytes in all";
        }
        return null;
    }

    /** La clé de l'entrée est l'identifiant déclaré par {@code app.yaml} : un écart est refusé, jamais corrigé en silence. */
    private UiAppDoc decode(BundleEntry entry) {
        if (!UiAppFiles.isValidId(entry.key())) {
            throw new InvalidBundleException(entry.type() + " key must be an interface identifier (kebab-case)");
        }
        UiAppDoc doc = PromotionSupport.decode(codec, entry, UiAppDoc.class);
        Optional<String> declared = UiAppFiles.declaredId(doc.files());
        if (declared.isEmpty() || !declared.get().equals(entry.key())) {
            throw new InvalidBundleException(entry.type() + " key must equal the id declared by app.yaml");
        }
        return doc;
    }

    private static PlanEntry blocked(BundleEntry entry, String reason) {
        return new PlanEntry(entry.type(), entry.key(), PlanAction.BLOCKED, PromotionSupport.cap(reason));
    }
}
