package be.myrmacta.infrastructure.mcp.resource;

import be.myrmacta.domain.workflow.palette.port.in.ListBuildingBlocksUseCase;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import org.springframework.ai.mcp.annotation.McpResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * D-MCP-LC-RESOURCES (spec 46, §159) — référence de conception servie par le serveur, donc alignée sur la version qui valide :
 * guide de conception, langage d'expression, manifeste de flavor, catalogue de briques BPMN. <b>Aucune donnée de tenant</b> :
 * contenu statique du jar, ou catalogue de briques (le même que l'éditeur et {@code list_bpmn_building_blocks}). Utiles dans
 * les deux modes ; chaque ressource est bornée ({@link #MAX_BYTES}).
 */
@Component
public class DesignResources {

    public static final String GUIDE_URI = "myrmacta://guide/design";
    public static final String EXPRESSIONS_URI = "myrmacta://reference/expressions";
    public static final String FLAVOR_MANIFEST_URI = "myrmacta://reference/flavor-manifest";
    public static final String BUILDING_BLOCKS_URI = "myrmacta://catalog/bpmn-building-blocks";

    public static final String BPMN_PATTERNS_URI = "myrmacta://reference/bpmn-patterns";
    public static final String BUNDLE_FILES_URI = "myrmacta://reference/bundle-files";
    public static final String BPMN_GUIDE_URI = "myrmacta://guide/bpmn-conception";

    /** Borne des guides complets (le guide BPMN dépasse {@link #MAX_BYTES} : à lire à la demande, pas en entrée). */
    public static final int MAX_GUIDE_BYTES = 192 * 1024;

    /** Borne de taille d'une ressource (le contexte de l'agent est le facteur limitant). */
    public static final int MAX_BYTES = 64 * 1024;

    private final ListBuildingBlocksUseCase buildingBlocks;
    private final ObjectMapper objectMapper;

    public DesignResources(ListBuildingBlocksUseCase buildingBlocks, ObjectMapper objectMapper) {
        this.buildingBlocks = Objects.requireNonNull(buildingBlocks, "buildingBlocks");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
    }

    @McpResource(
            uri = GUIDE_URI,
            name = "myrmacta_design_guide",
            mimeType = "text/markdown",
            description = "How to design Myrmacta configuration through this server: modes, order of production, dry runs, "
                    + "drafts and publication, secrets, common mistakes. Read first.")
    public String designGuide() {
        return classpathText("design-guide.md");
    }

    @McpResource(
            uri = EXPRESSIONS_URI,
            name = "myrmacta_expression_language",
            mimeType = "text/markdown",
            description = "The bounded JSONata business expression language: roots, allowed functions, rules and bounds.")
    public String expressionLanguage() {
        return classpathText("expressions.md");
    }

    @McpResource(
            uri = FLAVOR_MANIFEST_URI,
            name = "myrmacta_flavor_manifest",
            mimeType = "text/markdown",
            description = "Layout and manifest (flavor.yaml) of a flavor: a packaged, versioned Myrmacta solution.")
    public String flavorManifest() {
        return classpathText("flavor-manifest.md");
    }

    @McpResource(
            uri = BPMN_PATTERNS_URI,
            name = "myrmacta_bpmn_patterns",
            mimeType = "text/markdown",
            description = "BPMN design rules and proven XML: fidelity to the specification with the fewest steps, every palette block "
                    + "(notify with template, deadlines and timers, connector call, field mapping), error structure and validation limits. "
                    + "Read before writing a BPMN.")
    public String bpmnPatterns() {
        return classpathText("bpmn-patterns.md");
    }

    @McpResource(
            uri = BUNDLE_FILES_URI,
            name = "myrmacta_bundle_files",
            mimeType = "text/markdown",
            description = "Exact shape of every file of a configuration bundle or flavor (dossier types, groups, connectors, templates, DMN, "
                    + "workflow configs, deadlines, calendar). Read before writing the first artefact.")
    public String bundleFiles() {
        return classpathText("bundle-files.md");
    }

    @McpResource(
            uri = BPMN_GUIDE_URI,
            name = "myrmacta_bpmn_guide",
            mimeType = "text/markdown",
            description = "The complete BPMN design guide of the platform (reference, large: read the section you need, after "
                    + "myrmacta_bpmn_patterns).")
    public String bpmnGuide() {
        return classpathText("GUIDE-CONCEPTION-BPMN.md", MAX_GUIDE_BYTES);
    }

    @McpResource(
            uri = BUILDING_BLOCKS_URI,
            name = "myrmacta_bpmn_building_blocks",
            mimeType = "application/json",
            description = "Catalogue of the BPMN palette blocks (same as the tool list_bpmn_building_blocks).")
    public String bpmnBuildingBlocks() {
        ListBuildingBlocksUseCase.Catalog catalog = buildingBlocks.list();
        return bounded(objectMapper.writeValueAsString(catalog));
    }

    private static String classpathText(String file) {
        return classpathText(file, MAX_BYTES);
    }

    private static String classpathText(String file, int maxBytes) {
        try (InputStream in = DesignResources.class.getResourceAsStream("/mcp/guides/" + file)) {
            if (in == null) {
                throw new IllegalStateException("missing MCP guide " + file);
            }
            return bounded(new String(in.readAllBytes(), StandardCharsets.UTF_8), maxBytes);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String bounded(String text) {
        return bounded(text, MAX_BYTES);
    }

    private static String bounded(String text, int maxBytes) {
        if (text.getBytes(StandardCharsets.UTF_8).length > maxBytes) {
            throw new IllegalStateException("MCP resource larger than " + maxBytes + " bytes");
        }
        return text;
    }
}
