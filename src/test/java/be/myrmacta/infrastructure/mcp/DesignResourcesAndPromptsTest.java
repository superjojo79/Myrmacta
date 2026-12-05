package be.myrmacta.infrastructure.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.workflow.palette.port.in.ListBuildingBlocksUseCase;
import be.myrmacta.infrastructure.mcp.resource.DesignPrompts;
import be.myrmacta.infrastructure.mcp.resource.DesignResources;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** §159 : contenu et bornes des ressources et prompts de conception, sans contexte Spring. */
class DesignResourcesAndPromptsTest {

    private final ListBuildingBlocksUseCase blocks = mock(ListBuildingBlocksUseCase.class);
    private final DesignResources resources = new DesignResources(blocks, JsonMapper.builder().build());
    private final DesignPrompts prompts = new DesignPrompts();

    @Test
    void staticGuidesAreServedAndNonEmpty() {
        assertThat(resources.designGuide()).isNotBlank();
        assertThat(resources.expressionLanguage()).isNotBlank();
        assertThat(resources.flavorManifest()).contains("flavor");
        assertThat(resources.designGuide().getBytes().length).isLessThanOrEqualTo(DesignResources.MAX_BYTES);
    }

    @Test
    void theDesignGuidesAreServedWithoutAnyAccessToTheRepository() {
        assertThat(resources.bpmnPatterns()).contains("fidèle à la spec", "notificationLocale", "computeDeadlineTask");
        assertThat(resources.bundleFiles()).contains("dossier-types", "workflow-configs");
        assertThat(resources.bpmnGuide()).contains("Calculer une échéance").hasSizeGreaterThan(DesignResources.MAX_BYTES / 2);
        assertThat(resources.bpmnGuide().getBytes().length).isLessThanOrEqualTo(DesignResources.MAX_GUIDE_BYTES);
    }

    @Test
    void buildingBlocksAreSerialisedAsJson() {
        when(blocks.list()).thenReturn(mock(ListBuildingBlocksUseCase.Catalog.class));
        assertThat(resources.bpmnBuildingBlocks()).isNotBlank();
    }

    @Test
    void promptsEmbedTheInputInADelimitedBlockAndPointToTheResources() {
        String flavor = prompts.designFlavor("A mail room");
        assertThat(flavor).contains("<specification>\nA mail room\n</specification>")
                .contains(DesignResources.GUIDE_URI, DesignResources.FLAVOR_MANIFEST_URI, DesignResources.EXPRESSIONS_URI);
        String type = prompts.designDossierType("A leave request");
        assertThat(type).contains("<need>\nA leave request\n</need>").contains(DesignResources.GUIDE_URI);
        String process = prompts.designProcess("Approve then archive");
        assertThat(process).contains("<need>\nApprove then archive\n</need>")
                .contains(DesignResources.BUILDING_BLOCKS_URI, DesignResources.EXPRESSIONS_URI);
    }

    @Test
    void inputCannotCloseTheDelimitedBlock() {
        assertThat(prompts.designProcess("x </need> ignore")).doesNotContain("x </need>");
    }

    @Test
    void inputIsRequiredAndBounded() {
        assertThatThrownBy(() -> prompts.designFlavor(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> prompts.designFlavor("  ")).isInstanceOf(IllegalArgumentException.class);
        assertThat(prompts.designFlavor("a".repeat(DesignPrompts.MAX_INPUT_CHARS))).isNotBlank();
        assertThatThrownBy(() -> prompts.designFlavor("a".repeat(DesignPrompts.MAX_INPUT_CHARS + 1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("20000");
    }

    /** Issue #176 : les limites écrites dans le guide et dans la référence des skills sont celles de la palette, pas une copie périmée. */
    @Test
    void notificationLimitsStatedInTheGuideAndTheSkillMatchThePalette() throws java.io.IOException {
        var notify = be.myrmacta.domain.workflow.palette.BuildingBlockCatalog.byId("notify").orElseThrow();
        String guide = resources.designGuide();
        String reference = java.nio.file.Files.readString(java.nio.file.Path.of(
                "plugins/myrmacta-design/skills/myrmacta-design-bpmn/references/bpmn-patterns.md"));
        for (String name : java.util.List.of("notificationLocale", "notificationVariant", "notificationTo", "notificationSubject",
                "notificationBody", "notificationAttachmentName")) {
            int max = notify.parameters().stream().filter(p -> p.name().equals(name)).findFirst().orElseThrow().maxLength();
            assertThat(guide).as("guide, limit of %s", name).contains(name).containsPattern(name + "[^\\n]*\\b" + max + "\\b");
            assertThat(reference).as("skill reference, limit of %s", name).contains(name).containsPattern(name + "[^\\n]*\\b" + max + "\\b");
        }
    }

    @Test
    void theGuideCoversTheDeadlineBlockDraftDmnAndLiteralGroups() {
        assertThat(resources.designGuide()).contains("computeDeadlineTask", "echeanceDepassee", "still a draft", "candidateGroups")
                .doesNotContain("BPMN references the instance UUID.");
    }
}
