package be.myrmacta.infrastructure.persistence.promotion;

import static org.assertj.core.api.Assertions.assertThat;

import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.promotion.model.ArtifactType;
import be.myrmacta.domain.promotion.model.BundleEntry;
import be.myrmacta.domain.promotion.model.ConfigurationBundle;
import be.myrmacta.domain.promotion.model.ImportOutcome;
import be.myrmacta.domain.promotion.model.PlanAction;
import be.myrmacta.domain.promotion.model.doc.ConfigDocs.UiAppDoc;
import be.myrmacta.domain.promotion.port.in.ExportConfigurationUseCase;
import be.myrmacta.domain.promotion.port.in.ImportConfigurationUseCase;
import be.myrmacta.domain.promotion.port.in.ImportConfigurationUseCase.Channel;
import be.myrmacta.domain.promotion.port.out.UiAppRepository;
import be.myrmacta.domain.promotion.port.out.UiValidator;
import be.myrmacta.infrastructure.promotion.JsonArtifactCodec;
import be.myrmacta.infrastructure.promotion.ZipConfigurationBundleCodec;
import be.myrmacta.support.OidcClientTestConfiguration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Interface applicative sur une vraie base : stockage remplacé en bloc (version +1), puis la chaîne complète
 * export → archive ZIP → lecture → plan → application, avec un validateur de test (le vrai est un lot suivant).
 */
@SpringBootTest
@Import({OidcClientTestConfiguration.class, UiAppPersistenceIT.StubValidator.class})
class UiAppPersistenceIT {

    private static final String TENANT = "tenant_dev";
    private static final AccessContext.User ADMIN = new AccessContext.User("admin-it", Set.of("TENANT_ADMIN"));
    private static final Map<String, String> FILES = Map.of("app.yaml", "id: demo\n", "screens/a.yaml", "id: a\n");

    @TestConfiguration
    static class StubValidator {
        @Bean
        @Primary
        UiValidator stubUiValidator() {
            return files -> UiValidator.Result.valid(List.of());
        }
    }

    @Autowired
    private UiAppRepository repository;

    @Autowired
    private ImportConfigurationUseCase importUseCase;

    @Autowired
    private ExportConfigurationUseCase exportUseCase;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private be.myrmacta.domain.promotion.port.out.UiAppAccessRepository accessRepository;

    @BeforeEach
    @AfterEach
    void wipe() {
        jdbc.update("delete from ui_app_access");
        jdbc.update("delete from ui_app");
    }

    @Test
    void theInterfaceIsReplacedAsAWholeAndItsVersionGrows() {
        assertThat(repository.find(TENANT, "demo")).isEmpty();
        var first = repository.replace(TENANT, "demo", FILES, "aaa", "u1", Instant.parse("2026-12-12T10:00:00Z"));
        assertThat(first.version()).isEqualTo(1);
        var second = repository.replace(TENANT, "demo", Map.of("app.yaml", "id: other\n"), "bbb", "u2", Instant.parse("2026-12-12T11:00:00Z"));
        assertThat(second.version()).isEqualTo(2);
        var read = repository.find(TENANT, "demo").orElseThrow();
        assertThat(read.files()).containsOnlyKeys("app.yaml");
        assertThat(read.sha256()).isEqualTo("bbb");
        assertThat(jdbc.queryForObject("select count(*) from ui_app", Integer.class)).isEqualTo(1);
    }

    @Test
    void anInterfaceTravelsThroughTheZipArchiveBetweenTwoInstances() {
        var json = new JsonArtifactCodec();
        var zip = new ZipConfigurationBundleCodec();
        var bundle = new ConfigurationBundle(4, Instant.parse("2026-12-12T10:00:00Z"), "source", "0.1",
                List.of(new BundleEntry(ArtifactType.UI_APP, "demo", json.encode(new UiAppDoc(FILES)))));
        ConfigurationBundle received = zip.read(zip.write(bundle));

        var plan = importUseCase.plan(ADMIN, received, Map.of(), Channel.ADMIN);
        assertThat(plan.entries()).singleElement().satisfies(e -> assertThat(e.action()).isEqualTo(PlanAction.CREATE));
        var report = importUseCase.apply(ADMIN, received, Map.of(), Map.of(), null, Channel.ADMIN);
        assertThat(report.entries()).singleElement().satisfies(e -> assertThat(e.outcome()).isEqualTo(ImportOutcome.APPLIED));
        assertThat(repository.find(TENANT, "demo").orElseThrow().files()).isEqualTo(new java.util.TreeMap<>(FILES));

        ConfigurationBundle exported = exportUseCase.export(ADMIN, "target");
        assertThat(exported.formatVersion()).isEqualTo(4);
        assertThat(exported.find(ArtifactType.UI_APP, "demo").orElseThrow().sha256())
                .isEqualTo(received.find(ArtifactType.UI_APP, "demo").orElseThrow().sha256());
        assertThat(importUseCase.plan(ADMIN, exported, Map.of(), Channel.ADMIN).entries().stream()
                .filter(e -> e.type() == ArtifactType.UI_APP))
                .singleElement().satisfies(e -> assertThat(e.action()).isEqualTo(PlanAction.UNCHANGED));
    }

    @Test
    void severalInterfacesAreStoredIndependentlyAndCounted() {
        Instant at = Instant.parse("2026-12-14T10:00:00Z");
        repository.replace(TENANT, "alpha", Map.of("app.yaml", "id: alpha\n"), "a", "u1", at);
        repository.replace(TENANT, "beta", Map.of("app.yaml", "id: beta\n", "x", "123"), "b", "u1", at);
        repository.replace(TENANT, "alpha", Map.of("app.yaml", "id: alpha\n", "y", "1"), "a2", "u1", at);
        assertThat(repository.list(TENANT)).extracting("appId").containsExactly("alpha", "beta");
        assertThat(repository.find(TENANT, "alpha").orElseThrow().version()).isEqualTo(2);
        assertThat(repository.find(TENANT, "beta").orElseThrow().version()).isEqualTo(1);
        long betaChars = jdbc.queryForObject("select octet_length(files) from ui_app where app_id = 'beta'", Long.class);
        assertThat(repository.usageExcluding(TENANT, java.util.Set.of("alpha"))).isEqualTo(new UiAppRepository.Usage(1, betaChars));
        assertThat(repository.usageExcluding(TENANT, java.util.Set.of("gamma")).apps()).isEqualTo(2);
    }

    /** L'expression de la migration 060 : l'identifiant d'une ligne existante est celui de son app.yaml, à défaut « app ». */
    @Test
    void theMigrationDerivesTheIdFromAppYamlOrFallsBackToApp() {
        String sql = "select coalesce(substring((?::json ->> 'app.yaml') from "
                + "'(?n)^id:[ \\t]+[\"'']?([a-z][a-z0-9-]{0,63})[\"'']?[ \\t]*(#[^\\n]*)?\\r?$'), 'app')";
        assertThat(jdbc.queryForObject(sql, String.class, "{\"app.yaml\":\"ui-format: 0.1.0\\nid: onboarding-collaborateur\\nlabel: x\\n\"}"))
                .isEqualTo("onboarding-collaborateur");
        assertThat(jdbc.queryForObject(sql, String.class, "{\"app.yaml\":\"label: x\\n\"}")).isEqualTo("app");
        assertThat(jdbc.queryForObject(sql, String.class, "{}")).isEqualTo("app");
        assertThat(jdbc.queryForObject(sql, String.class, "{\"app.yaml\":\"id: \\\"quoted-id\\\" # note\\nlabel: x\\n\"}")).isEqualTo("quoted-id");
        assertThat(jdbc.queryForObject(sql, String.class, "{\"app.yaml\":\"  id: nested\\n\"}")).isEqualTo("app");
    }

    @Test
    void anInterfaceExistsOnlyOnceInstalledAndForItsTenant() {
        assertThat(repository.exists(TENANT, "alpha")).isFalse();
        repository.replace(TENANT, "alpha", Map.of("app.yaml", "id: alpha\n"), "a", "u1", Instant.parse("2026-12-14T10:00:00Z"));
        assertThat(repository.exists(TENANT, "alpha")).isTrue();
        assertThat(repository.exists(TENANT, "beta")).isFalse();
        assertThat(repository.exists("other_tenant", "alpha")).isFalse();
    }

    @Test
    void theFingerprintOfAnInstalledInterfaceIsReadWithoutItsFiles() {
        assertThat(repository.fingerprint(TENANT, "alpha")).isEmpty();
        repository.replace(TENANT, "alpha", Map.of("app.yaml", "id: alpha\n"), "fp-1", "u1", Instant.parse("2026-12-14T10:00:00Z"));
        assertThat(repository.fingerprint(TENANT, "alpha")).contains("fp-1");
        repository.replace(TENANT, "alpha", Map.of("app.yaml", "id: alpha\n", "x", "1"), "fp-2", "u1", Instant.parse("2026-12-14T10:00:00Z"));
        assertThat(repository.fingerprint(TENANT, "alpha")).contains("fp-2");
        assertThat(repository.fingerprint("other_tenant", "alpha")).isEmpty();
    }

    @Test
    void anInstanceWithoutInterfaceExportsFormat3() {
        assertThat(exportUseCase.export(ADMIN, "x").formatVersion()).isEqualTo(3);
    }

    /** Revue de clôture : deux imports simultanés ne perdent ni version ni contenu en silence, à la création comme au remplacement. */
    @Test
    void twoSimultaneousReplacementsBothCountAndTheVersionsAreDistinct() throws Exception {
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 2; round++) {
                var barrier = new java.util.concurrent.CyclicBarrier(2);
                int base = round * 2;
                java.util.List<java.util.concurrent.Future<Integer>> calls = new java.util.ArrayList<>();
                for (int who = 0; who < 2; who++) {
                    int n = who;
                    calls.add(pool.submit(() -> {
                        barrier.await();
                        return repository.replace(TENANT, "demo", Map.of("app.yaml", "id: " + n + "\n"), "sha" + n, "u" + n,
                                Instant.parse("2026-12-12T10:00:00Z")).version();
                    }));
                }
                var versions = new java.util.TreeSet<Integer>();
                for (var call : calls) {
                    versions.add(call.get(30, java.util.concurrent.TimeUnit.SECONDS));
                }
                assertThat(versions).containsExactly(base + 1, base + 2);
                assertThat(repository.find(TENANT, "demo").orElseThrow().version()).isEqualTo(base + 2);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void versionsListEveryInterfaceInPlaceInOrder() {
        repository.replace(TENANT, "zeta", FILES, "s1", "u", Instant.parse("2026-12-14T10:00:00Z"));
        repository.replace(TENANT, "alpha", FILES, "s2", "u", Instant.parse("2026-12-14T10:00:00Z"));
        repository.replace(TENANT, "alpha", FILES, "s3", "u", Instant.parse("2026-12-14T10:01:00Z"));
        assertThat(repository.versions(TENANT)).containsExactly(Map.entry("alpha", 2), Map.entry("zeta", 1));
        assertThat(repository.versions("other_tenant")).isEmpty();
    }

    @Test
    void accessGroupsAreReplacedPerInterfaceAndScopedToTheTenant() {
        accessRepository.replace(TENANT, "demo", Set.of("RH", "IT"));
        accessRepository.replace(TENANT, "other", Set.of("RH"));
        accessRepository.replace("other_tenant", "demo", Set.of("COMPTA"));
        assertThat(accessRepository.groups(TENANT, "demo")).containsExactlyInAnyOrder("RH", "IT");
        assertThat(accessRepository.all(TENANT)).containsOnlyKeys("demo", "other");
        accessRepository.replace(TENANT, "demo", Set.of("IT"));
        assertThat(accessRepository.groups(TENANT, "demo")).containsExactly("IT");
        assertThat(accessRepository.groups("other_tenant", "demo")).containsExactly("COMPTA");
        accessRepository.replace(TENANT, "demo", Set.of());
        assertThat(accessRepository.groups(TENANT, "demo")).isEmpty();
        assertThat(accessRepository.groups(TENANT, "ghost")).isEmpty();
        jdbc.update("delete from ui_app_access");
    }

    @Test
    void replacingTheFilesKeepsTheAccessGroups() {
        repository.replace(TENANT, "demo", FILES, "s1", "u", Instant.parse("2026-12-14T10:00:00Z"));
        accessRepository.replace(TENANT, "demo", Set.of("RH"));
        repository.replace(TENANT, "demo", FILES, "s2", "u", Instant.parse("2026-12-14T10:01:00Z"));
        assertThat(accessRepository.groups(TENANT, "demo")).containsExactly("RH");
    }
}
