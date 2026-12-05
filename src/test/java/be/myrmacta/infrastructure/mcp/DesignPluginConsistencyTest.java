package be.myrmacta.infrastructure.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import be.myrmacta.infrastructure.mcp.resource.DesignResources;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * §159 — le plugin de skills {@code plugins/myrmacta-design} ne dérive pas du serveur : tout outil, prompt ou resource MCP cité par un
 * skill existe dans le code ; chaque skill a un nom, une description et une ligne « Cible » ; aucun skill ne reprend une convention de
 * développement de la plateforme ; le jeu de déclenchement ne vise que des skills qui existent.
 */
class DesignPluginConsistencyTest {

    private static final Path PLUGIN = Path.of("plugins/myrmacta-design");
    private static final Set<String> PROMPTS = Set.of("design_flavor", "design_dossier_type", "design_process");
    private static final Set<String> RESOURCE_URIS = Set.of(DesignResources.GUIDE_URI, DesignResources.EXPRESSIONS_URI,
            DesignResources.FLAVOR_MANIFEST_URI, DesignResources.BUILDING_BLOCKS_URI, DesignResources.BPMN_PATTERNS_URI,
            DesignResources.BUNDLE_FILES_URI, DesignResources.BPMN_GUIDE_URI);
    private static final Pattern SNAKE_TOKEN = Pattern.compile("`([a-z]+(?:_[a-z]+)+)`");
    private static final Pattern URI_TOKEN = Pattern.compile("myrmacta://[a-z/-]+");
    private static final List<String> DEVELOPMENT_CONVENTIONS =
            List.of("myrmacta-conventions", "./mvnw", "TODO §", "ArchUnit", ".project-skills", "docs/ai/");

    @Test
    void everySkillHasANameADescriptionAndATarget() throws IOException {
        List<Path> skills = skills();
        assertThat(skills).hasSizeGreaterThanOrEqualTo(9);
        for (Path skill : skills) {
            String text = Files.readString(skill.resolve("SKILL.md"));
            String dir = skill.getFileName().toString();
            assertThat(text).as(dir).startsWith("---\nname: " + dir + "\ndescription: ");
            String description = text.lines().skip(2).findFirst().orElseThrow().substring("description: ".length());
            assertThat(description.length()).as("description of %s", dir).isBetween(60, 400);
            assertThat(text).as(dir).contains("\nCible : Myrmacta ");
        }
    }

    @Test
    void everyToolPromptAndResourceCitedBySkillsExists() throws IOException {
        Set<String> tools = McpToolModes.classifiedTools();
        List<String> unknown = new ArrayList<>();
        for (Path skill : skills()) {
            String text = Files.readString(skill.resolve("SKILL.md"));
            Matcher snake = SNAKE_TOKEN.matcher(text);
            while (snake.find()) {
                String token = snake.group(1);
                if (!tools.contains(token) && !PROMPTS.contains(token)) {
                    unknown.add(skill.getFileName() + " -> " + token);
                }
            }
            Matcher uri = URI_TOKEN.matcher(text);
            while (uri.find()) {
                if (!RESOURCE_URIS.contains(uri.group())) {
                    unknown.add(skill.getFileName() + " -> " + uri.group());
                }
            }
        }
        assertThat(unknown).as("outil, prompt ou resource cité mais inexistant").isEmpty();
    }

    @Test
    void skillsDoNotCarryPlatformDevelopmentConventions() throws IOException {
        for (Path skill : skills()) {
            String text = Files.readString(skill.resolve("SKILL.md"));
            for (String forbidden : DEVELOPMENT_CONVENTIONS) {
                assertThat(text).as("%s ne doit pas citer « %s »", skill.getFileName(), forbidden).doesNotContain(forbidden);
            }
        }
    }

    @Test
    void theTriggerSetOnlyTargetsExistingSkills() throws IOException {
        JsonNode cases = JsonMapper.builder().build().readTree(PLUGIN.resolve("evals/triggers.json").toFile()).get("cases");
        Set<String> names = new java.util.HashSet<>();
        skills().forEach(s -> names.add(s.getFileName().toString()));
        assertThat(cases.size()).isGreaterThanOrEqualTo(20);
        for (JsonNode c : cases) {
            if (!c.get("expected").isNull()) {
                assertThat(names).contains(c.get("expected").asString());
            }
        }
        // chaque skill est visé par au moins une demande
        Set<String> targeted = new java.util.HashSet<>();
        cases.forEach(c -> {
            if (!c.get("expected").isNull()) {
                targeted.add(c.get("expected").asString());
            }
        });
        assertThat(targeted).containsAll(names);
    }

    @Test
    void theMarketplaceAndThePluginDeclareTheSamePlugin() throws IOException {
        var mapper = JsonMapper.builder().build();
        JsonNode plugin = mapper.readTree(PLUGIN.resolve(".claude-plugin/plugin.json").toFile());
        JsonNode marketplace = mapper.readTree(Path.of(".claude-plugin/marketplace.json").toFile());
        assertThat(marketplace.get("plugins").get(0).get("name").asString()).isEqualTo(plugin.get("name").asString());
        assertThat(marketplace.get("plugins").get(0).get("source").asString()).isEqualTo("./plugins/myrmacta-design");
    }

    private static List<Path> skills() throws IOException {
        try (Stream<Path> dirs = Files.list(PLUGIN.resolve("skills"))) {
            return dirs.filter(Files::isDirectory).sorted().toList();
        }
    }
}
