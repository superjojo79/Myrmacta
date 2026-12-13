package be.myrmacta.domain.promotion.artifact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.promotion.model.ArtifactType;
import be.myrmacta.domain.promotion.model.BundleEntry;
import be.myrmacta.domain.promotion.model.InvalidBundleException;
import be.myrmacta.domain.promotion.model.PlanAction;
import be.myrmacta.domain.promotion.model.PlanEntry;
import be.myrmacta.domain.promotion.model.UiAppSnapshot;
import be.myrmacta.domain.promotion.model.doc.ConfigDocs.UiAppDoc;
import be.myrmacta.domain.promotion.port.out.UiAppRepository;
import be.myrmacta.domain.promotion.port.out.UiValidator;
import be.myrmacta.infrastructure.promotion.JsonArtifactCodec;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Interface applicative dans un bundle : export, plan (échec fermé, validation, inchangé) et application. */
class UiAppArtifactsTest {

    private static final String TENANT = "t1";
    private final JsonArtifactCodec codec = new JsonArtifactCodec();
    private final Map<String, String> files = Map.of("app.yaml", "id: demo\n", "screens/a.yaml", "id: a\n");

    private static final class Memory implements UiAppRepository {
        UiAppSnapshot current;
        String lastActor;

        @Override
        public Optional<UiAppSnapshot> find(String tenantId) {
            return Optional.ofNullable(current);
        }

        @Override
        public UiAppSnapshot replace(String tenantId, Map<String, String> f, String sha256, String actorId, Instant at) {
            lastActor = actorId;
            current = new UiAppSnapshot(f, sha256, current == null ? 1 : current.version() + 1);
            return current;
        }
    }

    private UiAppArtifacts artifacts(Memory repo, UiValidator validator) {
        return new UiAppArtifacts(TENANT, codec, repo, validator, Instant::now);
    }

    private BundleEntry entry(Map<String, String> f) {
        return new BundleEntry(ArtifactType.UI_APP, "app", codec.encode(new UiAppDoc(f)));
    }

    private static final UiValidator OK = f -> UiValidator.Result.valid(List.of());

    @Test
    void exportsNothingWithoutAnInterfaceAndTheDocumentWithOne() {
        Memory repo = new Memory();
        assertThat(artifacts(repo, OK).export()).isEmpty();
        repo.current = new UiAppSnapshot(files, "x", 3);
        List<BundleEntry> out = artifacts(repo, OK).export();
        assertThat(out).hasSize(1);
        assertThat(out.get(0).type()).isEqualTo(ArtifactType.UI_APP);
        assertThat(out.get(0).key()).isEqualTo("app");
        assertThat(codec.decode(out.get(0).content(), UiAppDoc.class).files()).isEqualTo(new java.util.TreeMap<>(files));
    }

    @Test
    void withoutAValidatorTheImportIsBlockedAndNothingIsWritten() {
        Memory repo = new Memory();
        PlanEntry plan = artifacts(repo, f -> UiValidator.Result.unavailable()).plan(entry(files), List::of, List.of());
        assertThat(plan.action()).isEqualTo(PlanAction.BLOCKED);
        assertThat(plan.reason()).contains("validator");
        assertThat(repo.current).isNull();
    }

    @Test
    void anInvalidInterfaceIsBlockedWithItsDiagnosticsCapped() {
        String error = "x".repeat(PromotionSupport.MAX_REASON_CHARS * 2);
        PlanEntry plan = artifacts(new Memory(), f -> UiValidator.Result.invalid(List.of("UI-SCH-001 " + error))).plan(entry(files), List::of, List.of());
        assertThat(plan.action()).isEqualTo(PlanAction.BLOCKED);
        assertThat(plan.reason()).startsWith("UI-SCH-001").hasSizeLessThanOrEqualTo(PromotionSupport.MAX_REASON_CHARS + 1);
    }

    @Test
    void createsUpdatesAndRecognisesAnUnchangedInterface() {
        Memory repo = new Memory();
        UiAppArtifacts a = artifacts(repo, OK);
        assertThat(a.plan(entry(files), List::of, List.of()).action()).isEqualTo(PlanAction.CREATE);
        assertThat(a.apply("u1", entry(files), PlanAction.CREATE, List::of)).contains("created");
        assertThat(repo.current.version()).isEqualTo(1);
        assertThat(repo.lastActor).isEqualTo("u1");
        assertThat(a.plan(entry(files), List::of, List.of()).action()).isEqualTo(PlanAction.UNCHANGED);
        Map<String, String> changed = Map.of("app.yaml", "id: demo2\n");
        assertThat(a.plan(entry(changed), List::of, List.of()).action()).isEqualTo(PlanAction.UPDATE);
        assertThat(a.apply("u1", entry(changed), PlanAction.UPDATE, List::of)).contains("updated").contains("version 2");
        assertThat(repo.current.files()).isEqualTo(changed);
    }

    @Test
    void validatorWarningsAreKeptInTheirPlanRow() {
        PlanEntry plan = artifacts(new Memory(), f -> UiValidator.Result.valid(List.of("UI-REF-009 écran inutilisé"))).plan(entry(files), List::of, List.of());
        assertThat(plan.action()).isEqualTo(PlanAction.CREATE);
        assertThat(plan.reason()).startsWith(PromotionSupport.WARNING + "UI-REF-009");
    }

    @Test
    void theApplicationRevalidatesAndRefusesWhatThePlanWouldBlock() {
        Memory repo = new Memory();
        assertThatThrownBy(() -> artifacts(repo, f -> UiValidator.Result.unavailable()).apply("u1", entry(files), PlanAction.CREATE, List::of))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("validator");
        assertThat(repo.current).isNull();
    }

    @Test
    void aKeyOtherThanAppIsRefused() {
        BundleEntry wrong = new BundleEntry(ArtifactType.UI_APP, "other", codec.encode(new UiAppDoc(files)));
        assertThatThrownBy(() -> artifacts(new Memory(), OK).plan(wrong, List::of, List.of())).isInstanceOf(InvalidBundleException.class);
    }

    @Test
    void theApplicationRevalidatesAgainstTheCurrentConfigurationAndReadsItOnlyThen() {
        var seen = new java.util.concurrent.atomic.AtomicReference<Map<String, String>>();
        var reads = new java.util.concurrent.atomic.AtomicInteger();
        UiValidator validator = f -> {
            seen.set(f);
            return UiValidator.Result.valid(List.of());
        };
        var dossier = new BundleEntry(ArtifactType.DOSSIER_TYPE, "D", "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Memory repo = new Memory();
        artifacts(repo, validator).apply("u1", entry(files), PlanAction.CREATE, () -> {
            reads.incrementAndGet();
            return List.of(dossier);
        });
        assertThat(reads).hasValue(1);
        assertThat(seen.get().keySet()).contains("bundle/dossier-types/D.json", "ui/app.yaml");
    }

    @Test
    void anOversizedContextBlocksThePlanWithAFixedMessage() {
        var big = new BundleEntry(ArtifactType.BPMN, "p", new byte[(int) be.myrmacta.domain.promotion.artifact.UiValidationInput.MAX_BYTES]);
        PlanEntry plan = artifacts(new Memory(), OK).plan(entry(files), () -> List.of(big), List.of());
        assertThat(plan.action()).isEqualTo(PlanAction.BLOCKED);
        assertThat(plan.reason()).contains("too large");
    }
}
