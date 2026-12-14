package be.myrmacta.domain.promotion.artifact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.promotion.model.ArtifactType;
import be.myrmacta.domain.promotion.model.BundleEntry;
import be.myrmacta.domain.promotion.model.InvalidBundleException;
import be.myrmacta.domain.promotion.model.PlanAction;
import be.myrmacta.domain.promotion.model.PlanEntry;
import be.myrmacta.domain.promotion.model.ConfigurationBundle;
import be.myrmacta.domain.promotion.model.UiAppFiles;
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
        final Map<String, UiAppSnapshot> apps = new java.util.TreeMap<>();
        String lastActor;
        UiAppRepository.Usage usageOverride;

        UiAppSnapshot current() {
            return apps.get("demo");
        }

        @Override
        public Optional<UiAppSnapshot> find(String tenantId, String appId) {
            return Optional.ofNullable(apps.get(appId));
        }

        @Override
        public Optional<String> fingerprint(String tenantId, String appId) {
            return Optional.ofNullable(apps.get(appId)).map(UiAppSnapshot::sha256);
        }

        @Override
        public boolean exists(String tenantId, String appId) {
            return apps.containsKey(appId);
        }

        @Override
        public List<UiAppSnapshot> list(String tenantId) {
            return List.copyOf(apps.values());
        }

        @Override
        public java.util.SortedMap<String, Integer> versions(String tenantId) {
            var result = new java.util.TreeMap<String, Integer>();
            apps.values().forEach(a -> result.put(a.appId(), a.version()));
            return result;
        }

        @Override
        public Usage usageExcluding(String tenantId, java.util.Collection<String> appIds) {
            if (usageOverride != null) {
                return usageOverride;
            }
            var others = apps.values().stream().filter(a -> !appIds.contains(a.appId())).toList();
            return new Usage(others.size(), others.stream().mapToLong(a -> UiAppFiles.encodedBytes(a.files())).sum());
        }

        @Override
        public UiAppSnapshot replace(String tenantId, String appId, Map<String, String> f, String sha256, String actorId, Instant at) {
            lastActor = actorId;
            UiAppSnapshot before = apps.get(appId);
            UiAppSnapshot saved = new UiAppSnapshot(appId, f, sha256, before == null ? 1 : before.version() + 1);
            apps.put(appId, saved);
            return saved;
        }
    }

    private UiAppArtifacts artifacts(Memory repo, UiValidator validator) {
        return new UiAppArtifacts(TENANT, codec, repo, validator, Instant::now);
    }

    private BundleEntry entry(Map<String, String> f) {
        return new BundleEntry(ArtifactType.UI_APP, "demo", codec.encode(new UiAppDoc(f)));
    }

    private static final UiValidator OK = f -> UiValidator.Result.valid(List.of());

    @Test
    void exportsNothingWithoutAnInterfaceAndTheDocumentWithOne() {
        Memory repo = new Memory();
        assertThat(artifacts(repo, OK).export()).isEmpty();
        repo.apps.put("demo", new UiAppSnapshot("demo", files, "x", 3));
        repo.apps.put("autre", new UiAppSnapshot("autre", Map.of("app.yaml", "id: autre\n"), "y", 1));
        List<BundleEntry> out = artifacts(repo, OK).export();
        assertThat(out).hasSize(2);
        assertThat(out.get(1).key()).isEqualTo("demo");
        out = out.subList(1, 2);
        assertThat(out.get(0).type()).isEqualTo(ArtifactType.UI_APP);
        assertThat(codec.decode(out.get(0).content(), UiAppDoc.class).files()).isEqualTo(new java.util.TreeMap<>(files));
    }

    @Test
    void withoutAValidatorTheImportIsBlockedAndNothingIsWritten() {
        Memory repo = new Memory();
        PlanEntry plan = artifacts(repo, f -> UiValidator.Result.unavailable()).plan(entry(files), List::of, List.of());
        assertThat(plan.action()).isEqualTo(PlanAction.BLOCKED);
        assertThat(plan.reason()).contains("validator");
        assertThat(repo.apps).isEmpty();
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
        assertThat(repo.current().version()).isEqualTo(1);
        assertThat(repo.lastActor).isEqualTo("u1");
        assertThat(a.plan(entry(files), List::of, List.of()).action()).isEqualTo(PlanAction.UNCHANGED);
        Map<String, String> changed = Map.of("app.yaml", "id: demo\nlabel: x\n");
        assertThat(a.plan(entry(changed), List::of, List.of()).action()).isEqualTo(PlanAction.UPDATE);
        assertThat(a.apply("u1", entry(changed), PlanAction.UPDATE, List::of)).contains("updated").contains("version 2");
        assertThat(repo.current().files()).isEqualTo(changed);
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
        assertThat(repo.apps).isEmpty();
    }

    @Test
    void aKeyThatIsNotTheDeclaredIdIsBlocked() {
        BundleEntry wrong = new BundleEntry(ArtifactType.UI_APP, "other", codec.encode(new UiAppDoc(files)));
        PlanEntry plan = artifacts(new Memory(), OK).plan(wrong, List::of, List.of());
        assertThat(plan.action()).isEqualTo(PlanAction.BLOCKED);
        assertThat(plan.reason()).contains("declared by app.yaml");
        Memory repo = new Memory();
        assertThatThrownBy(() -> artifacts(repo, OK).apply("u1", wrong, PlanAction.CREATE, List::of)).isInstanceOf(InvalidBundleException.class);
        assertThat(repo.apps).isEmpty();
    }

    @Test
    void anInterfaceWithoutADeclaredIdOrWithABadKeyIsBlocked() {
        Map<String, String> noId = Map.of("screens/a.yaml", "id: a\n");
        assertThat(artifacts(new Memory(), OK).plan(new BundleEntry(ArtifactType.UI_APP, "demo", codec.encode(new UiAppDoc(noId))),
                List::of, List.of()).action()).isEqualTo(PlanAction.BLOCKED);
        Map<String, String> bad = Map.of("app.yaml", "id: Demo\n");
        assertThat(artifacts(new Memory(), OK).plan(new BundleEntry(ArtifactType.UI_APP, "Demo", codec.encode(new UiAppDoc(bad))),
                List::of, List.of()).action()).isEqualTo(PlanAction.BLOCKED);
        Map<String, String> twice = Map.of("app.yaml", "id: demo\nid: demo\n");
        assertThat(artifacts(new Memory(), OK).plan(entry(twice), List::of, List.of()).action()).isEqualTo(PlanAction.BLOCKED);
    }

    @Test
    void severalInterfacesCoexistAndAnAbsentOneStaysInPlace() {
        Memory repo = new Memory();
        UiAppArtifacts a = artifacts(repo, OK);
        Map<String, String> other = Map.of("app.yaml", "id: autre\n");
        BundleEntry otherEntry = new BundleEntry(ArtifactType.UI_APP, "autre", codec.encode(new UiAppDoc(other)));
        a.apply("u1", entry(files), PlanAction.CREATE, List::of);
        a.apply("u1", otherEntry, PlanAction.CREATE, List::of);
        assertThat(repo.apps.keySet()).containsExactly("autre", "demo");
        assertThat(a.plan(otherEntry, List::of, List.of()).action()).isEqualTo(PlanAction.UNCHANGED);
        Map<String, String> changed = Map.of("app.yaml", "id: demo\n", "x.yaml", "a: 1\n");
        a.apply("u1", entry(changed), PlanAction.UPDATE, List::of);
        assertThat(repo.apps.get("autre").version()).isEqualTo(1);
        assertThat(repo.apps.get("demo").version()).isEqualTo(2);
    }

    @Test
    void anInstanceHoldsAtMostTwentyInterfacesButAnExistingOneCanBeReplaced() {
        Memory repo = new Memory();
        repo.usageOverride = new UiAppRepository.Usage(UiAppFiles.MAX_APPS - 1, 10);
        assertThat(artifacts(repo, OK).plan(entry(files), List::of, List.of()).action()).isEqualTo(PlanAction.CREATE);
        repo.usageOverride = new UiAppRepository.Usage(UiAppFiles.MAX_APPS, 10);
        PlanEntry plan = artifacts(repo, OK).plan(entry(files), List::of, List.of());
        assertThat(plan.action()).isEqualTo(PlanAction.BLOCKED);
        assertThat(plan.reason()).contains("at most 20 interfaces");
        assertThatThrownBy(() -> artifacts(repo, OK).apply("u1", entry(files), PlanAction.CREATE, List::of))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("at most 20");
        Memory full = new Memory();
        for (int i = 0; i < UiAppFiles.MAX_APPS - 1; i++) {
            full.apps.put("x" + i, new UiAppSnapshot("x" + i, Map.of("app.yaml", "id: x" + i + "\n"), "s", 1));
        }
        full.apps.put("demo", new UiAppSnapshot("demo", Map.of("app.yaml", "id: demo\n", "z", "1"), "z", 1));
        assertThat(artifacts(full, OK).plan(entry(files), List::of, List.of()).action()).isEqualTo(PlanAction.UPDATE);
    }

    /** Plan et application s'accordent : les interfaces que le même bundle a déjà planifiées comptent, celles qu'il remplace une seule fois. */
    @Test
    void theInterfacesAlreadyPlannedByTheSameBundleCountTowardTheLimits() {
        Memory repo = new Memory();
        for (int i = 0; i < 10; i++) {
            repo.apps.put("x" + i, new UiAppSnapshot("x" + i, Map.of("app.yaml", "id: x" + i + "\n"), "s", 1));
        }
        List<BundleEntry> planned = new java.util.ArrayList<>();
        for (int i = 0; i < 9; i++) { // 10 en place + 9 déjà planifiées + celle-ci = 20
            planned.add(new BundleEntry(ArtifactType.UI_APP, "n" + i, codec.encode(new UiAppDoc(Map.of("app.yaml", "id: n" + i + "\n")))));
        }
        assertThat(artifacts(repo, OK).plan(entry(files), List::of, planned).action()).isEqualTo(PlanAction.CREATE);
        planned.add(new BundleEntry(ArtifactType.UI_APP, "n9", codec.encode(new UiAppDoc(Map.of("app.yaml", "id: n9\n")))));
        assertThat(artifacts(repo, OK).plan(entry(files), List::of, planned).action()).isEqualTo(PlanAction.BLOCKED);
        // une interface déjà en place et replacée par le bundle ne compte qu'une fois
        planned.removeLast();
        planned.add(new BundleEntry(ArtifactType.UI_APP, "x0", codec.encode(new UiAppDoc(Map.of("app.yaml", "id: x0\n", "k", "v")))));
        assertThat(artifacts(repo, OK).plan(entry(files), List::of, planned).action()).isEqualTo(PlanAction.CREATE);
    }

    @Test
    void theInterfacesOfAnInstanceAreBoundedInEncodedBytes() {
        Memory repo = new Memory();
        long room = UiAppFiles.MAX_INSTANCE_BYTES - UiAppFiles.encodedBytes(files);
        repo.usageOverride = new UiAppRepository.Usage(1, room);
        assertThat(artifacts(repo, OK).plan(entry(files), List::of, List.of()).action()).isEqualTo(PlanAction.CREATE);
        repo.usageOverride = new UiAppRepository.Usage(1, room + 1);
        PlanEntry plan = artifacts(repo, OK).plan(entry(files), List::of, List.of());
        assertThat(plan.action()).isEqualTo(PlanAction.BLOCKED);
        assertThat(plan.reason()).contains("bytes in all");
        BundleEntry sibling = new BundleEntry(ArtifactType.UI_APP, "autre", codec.encode(new UiAppDoc(Map.of("app.yaml", "id: autre\n"))));
        repo.usageOverride = new UiAppRepository.Usage(1, room - sibling.content().length);
        assertThat(artifacts(repo, OK).plan(entry(files), List::of, List.of(sibling)).action()).isEqualTo(PlanAction.CREATE);
        repo.usageOverride = new UiAppRepository.Usage(1, room - sibling.content().length + 1);
        assertThat(artifacts(repo, OK).plan(entry(files), List::of, List.of(sibling)).action()).isEqualTo(PlanAction.BLOCKED);
    }

    @Test
    void anInstanceLimitLeavesRoomToExportTheWholeBundle() {
        assertThat(UiAppFiles.MAX_INSTANCE_BYTES).isLessThanOrEqualTo(ConfigurationBundle.MAX_TOTAL_BYTES - 10L * 1024 * 1024);
    }

    @Test
    void aContextThatCannotBeReadBlocksThePlanWithAFixedMessage() {
        PlanEntry plan = artifacts(new Memory(), OK).plan(entry(files), () -> {
            throw new IllegalStateException("secret detail");
        }, List.of());
        assertThat(plan.action()).isEqualTo(PlanAction.BLOCKED);
        assertThat(plan.reason()).contains("could not be read").doesNotContain("secret detail");
    }

    @Test
    void anOversizedContextBlocksThePlanWithAFixedMessage() {
        var big = new BundleEntry(ArtifactType.BPMN, "p", new byte[(int) be.myrmacta.domain.promotion.artifact.UiValidationInput.MAX_BYTES]);
        PlanEntry plan = artifacts(new Memory(), OK).plan(entry(files), () -> List.of(big), List.of());
        assertThat(plan.action()).isEqualTo(PlanAction.BLOCKED);
        assertThat(plan.reason()).contains("too large");
    }
}
