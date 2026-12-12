package be.myrmacta.domain.promotion.artifact;

import be.myrmacta.domain.promotion.model.ArtifactType;
import be.myrmacta.domain.promotion.model.BundleEntry;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Ensemble de fichiers soumis au validateur d'interface : un manifeste synthétique, les artefacts de configuration que le validateur
 * sait lire (état résultant de l'import : l'existant, recouvert par le bundle entrant) sous {@code bundle/}, et l'interface sous
 * {@code ui/}. Les types qu'il ne reconnaît pas sont omis : il les signalerait un à un sans rien dire de l'interface.
 */
public final class UiValidationInput {

    /** Types lus par le validateur (dossiers, workflows, schémas, groupes, connecteurs, BPMN, DMN, calendrier, notifications). */
    public static final Set<ArtifactType> RECOGNISED = Set.copyOf(EnumSet.of(
            ArtifactType.DOSSIER_TYPE, ArtifactType.TASK_QUESTION_SCHEMA, ArtifactType.CONNECTOR_INSTANCE, ArtifactType.DMN,
            ArtifactType.BPMN, ArtifactType.WORKFLOW_CONFIG, ArtifactType.USER_GROUP, ArtifactType.CALENDAR,
            ArtifactType.NOTIFICATION_TEMPLATE));

    static final String MANIFEST = "id: tenant\nversion: 0.0.0\nbundle-format: 3\n";

    private UiValidationInput() {
    }

    /** @param current configuration actuelle ; @param incoming entrées du bundle (elles recouvrent l'existant, type et clé égaux) */
    public static Map<String, String> assemble(Collection<BundleEntry> current, Collection<BundleEntry> incoming, Map<String, String> ui) {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("flavor.yaml", MANIFEST);
        for (Collection<BundleEntry> source : java.util.List.of(current, incoming)) {
            for (BundleEntry entry : source) {
                if (RECOGNISED.contains(entry.type())) {
                    files.put("bundle/" + entry.type().path(entry.key()), entry.text());
                }
            }
        }
        ui.forEach((path, text) -> files.put("ui/" + path, text));
        return files;
    }
}
