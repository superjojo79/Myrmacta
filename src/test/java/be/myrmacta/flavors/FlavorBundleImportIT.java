package be.myrmacta.flavors;

import static org.assertj.core.api.Assertions.assertThat;

import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.promotion.model.ArtifactType;
import be.myrmacta.domain.promotion.model.BundleEntry;
import be.myrmacta.domain.promotion.model.ConfigurationBundle;
import be.myrmacta.domain.promotion.model.ImportOutcome;
import be.myrmacta.domain.promotion.model.ImportPlan;
import be.myrmacta.domain.promotion.model.ImportReport;
import be.myrmacta.domain.promotion.model.ReportEntry;
import be.myrmacta.domain.promotion.model.PlanAction;
import be.myrmacta.domain.promotion.port.in.ImportConfigurationUseCase;
import be.myrmacta.support.OidcClientTestConfiguration;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.yaml.snakeyaml.Yaml;

/**
 * §159 — chaque flavor de {@code flavors/} est un MVP importable : son manifeste est cohérent avec son dossier, et son bundle passe l'import
 * <b>à blanc</b> sur la vraie application (validateurs BPMN, schémas, connecteurs) : aucun artefact en conflit, aucun bloqué hors
 * dépendance de seconde passe. Après un premier import, le second passage ne bloque plus rien. Cela applique la règle « une flavor
 * {@code mvp} est importable » ; le parcours métier de bout en bout se joue avec {@code demo/recipe.md}.
 */
@SpringBootTest(properties = "flowable.async-executor-activate=false")
@Import(OidcClientTestConfiguration.class)
class FlavorBundleImportIT {

    private static final Path FLAVORS = Path.of("flavors");
    private static final AccessContext.User ADMIN = AccessContext.user("flavor-import-test", Set.of("TENANT_ADMIN"));
    private static final Pattern PARAMETER = Pattern.compile("\\{\\{([A-Za-z0-9_.-]{1,64})}}");

    /** Les hôtes de l'exemple n'existent pas : la garde SSRF résout le DNS, ce que ce test n'a pas à faire. */
    @MockitoBean private be.myrmacta.infrastructure.notification.OutboundUrlGuard outboundUrlGuard;

    @Autowired private ImportConfigurationUseCase importer;

    @Test
    void everyFlavorHasACoherentManifest() throws IOException {
        for (Path flavor : flavors()) {
            Map<String, Object> manifest = manifest(flavor);
            String dir = flavor.getFileName().toString();
            assertThat(manifest).as(dir).containsKeys("id", "name", "version", "bundle-format", "maturity", "requires", "manual-steps", "recipe");
            assertThat(manifest.get("id")).as(dir).isEqualTo(dir);
            assertThat(manifest.get("bundle-format")).as(dir).isEqualTo(ConfigurationBundle.FORMAT_VERSION);
            assertThat(manifest.get("maturity").toString()).as(dir).isIn("mvp", "example");
            assertThat((List<?>) manifest.get("manual-steps")).as("manual-steps of %s", dir).isNotEmpty();
            assertThat(flavor.resolve(manifest.get("recipe").toString())).as("recipe of %s", dir).exists();
            assertThat(flavor.resolve("SPEC.md")).as(dir).exists();
            assertThat(flavor.resolve("README.md")).as(dir).exists();
            // aucun secret : un champ secret déclaré par un connecteur n'a pas de valeur dans le bundle
            assertThat(Files.readString(flavor.resolve("bundle/connectors/" + firstConnector(flavor) + ".json")))
                    .as("connector files of %s carry no secret value", dir).doesNotContain("\"authHeaderValue\"");
        }
    }

    @Test
    void everyFlavorBundleImportsOnTheRealApplicationInTwoRunsAndThenPlansCleanly() throws IOException {
        for (Path flavor : flavors()) {
            ConfigurationBundle bundle = load(flavor);
            Map<String, String> parameters = parametersOf(bundle);
            Map<String, Map<String, String>> secrets = secretsOf(flavor);

            // 1er passage : tout s'applique sauf le BPMN qui attend le connecteur créé par ce même import (et sa configuration)
            ImportReport first = importer.apply(ADMIN, bundle, secrets, parameters, bundle.sha256(), ImportConfigurationUseCase.Channel.ADMIN);
            assertThat(first.entries()).as("first run of %s", flavor)
                    .noneMatch(e -> e.outcome() == ImportOutcome.FAILED)
                    .noneMatch(e -> e.outcome() == ImportOutcome.SKIPPED && !waitsForFirstRun(e));

            // 2e passage : plus rien n'est bloqué ni en échec
            ImportReport second = importer.apply(ADMIN, bundle, secrets, parameters, bundle.sha256(), ImportConfigurationUseCase.Channel.ADMIN);
            assertThat(second.entries()).as("second run of %s: %s", flavor, second.entries())
                    .allMatch(e -> e.outcome() == ImportOutcome.APPLIED || e.outcome() == ImportOutcome.UNCHANGED);

            assertThat(unexpected(importer.plan(ADMIN, bundle, parameters))).as("plan after the import of %s", flavor).isEmpty();
        }
    }

    private static boolean waitsForFirstRun(ReportEntry e) {
        return (e.type() == ArtifactType.BPMN || e.type() == ArtifactType.WORKFLOW_CONFIG)
                && (e.message().contains("which this import creates") || e.message().contains("its BPMN process is blocked"));
    }

    /** Une valeur factice par champ secret déclaré au manifeste : à l'installation, c'est l'humain qui les saisit. */
    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, String>> secretsOf(Path flavor) throws IOException {
        Map<String, Map<String, String>> secrets = new TreeMap<>();
        Map<String, Object> prerequisites = (Map<String, Object>) manifest(flavor).getOrDefault("prerequisites", Map.of());
        for (Map<String, Object> connector : (List<Map<String, Object>>) prerequisites.getOrDefault("connectors", List.of())) {
            Map<String, String> values = new TreeMap<>();
            for (Object field : (List<Object>) connector.getOrDefault("secrets", List.of())) {
                values.put(field.toString(), "test-only-" + field);
            }
            secrets.put(connector.get("key").toString(), values);
        }
        return secrets;
    }

    /** Artefacts bloqués ou en conflit dans un plan. */
    private static List<String> unexpected(ImportPlan plan) {
        List<String> problems = new ArrayList<>();
        plan.entries().forEach(e -> {
            if (e.action() == PlanAction.BLOCKED || e.action() == PlanAction.CONFLICT) {
                problems.add(e.type() + " " + e.key() + " " + e.action() + ": " + e.reason());
            }
        });
        return problems;
    }

    private static List<Path> flavors() throws IOException {
        try (Stream<Path> dirs = Files.list(FLAVORS)) {
            return dirs.filter(d -> Files.exists(d.resolve("flavor.yaml"))).sorted().toList();
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> manifest(Path flavor) throws IOException {
        return new Yaml().load(Files.readString(flavor.resolve("flavor.yaml")));
    }

    private static String firstConnector(Path flavor) throws IOException {
        try (Stream<Path> files = Files.list(flavor.resolve("bundle/connectors"))) {
            String name = files.sorted().findFirst().orElseThrow().getFileName().toString();
            return name.substring(0, name.length() - ".json".length());
        }
    }

    /** Le dossier {@code bundle/} lu comme un bundle : type par répertoire, clé = nom de fichier sans extension. */
    private static ConfigurationBundle load(Path flavor) throws IOException {
        List<BundleEntry> entries = new ArrayList<>();
        for (ArtifactType type : ArtifactType.values()) {
            Path dir = flavor.resolve("bundle").resolve(type.directory());
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (Stream<Path> files = Files.list(dir)) {
                for (Path file : files.sorted().toList()) {
                    String name = file.getFileName().toString();
                    assertThat(name).as("file name of %s", file).endsWith(type.extension());
                    entries.add(new BundleEntry(type, name.substring(0, name.length() - type.extension().length()),
                            Files.readAllBytes(file)));
                }
            }
        }
        return new ConfigurationBundle(ConfigurationBundle.FORMAT_VERSION, Instant.parse("2026-12-04T10:00:00Z"),
                flavor.getFileName().toString(), "", entries);
    }

    /** Une valeur plausible par paramètre rencontré (le vrai jeu de valeurs est celui de l'environnement cible). */
    private static Map<String, String> parametersOf(ConfigurationBundle bundle) {
        Map<String, String> values = new TreeMap<>();
        for (BundleEntry e : bundle.entries()) {
            Matcher m = PARAMETER.matcher(new String(e.content(), StandardCharsets.UTF_8));
            while (m.find()) {
                String name = m.group(1);
                values.put(name, name.endsWith("URL") ? "https://" + name.toLowerCase().replace('_', '-') + ".example.com/api"
                        : name.endsWith("HOSTS") ? name.toLowerCase().replace('_', '-') + ".example.com"
                        : "value-" + name.toLowerCase());
            }
        }
        return values;
    }
}
