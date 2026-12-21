package be.myrmacta.infrastructure.flowable;

import be.myrmacta.domain.dossier.port.in.GetDossierUseCase;
import be.myrmacta.domain.dossier.port.out.DossierTypeRepository;
import be.myrmacta.domain.expression.model.ExpressionResult;
import be.myrmacta.domain.expression.port.out.ExpressionEnginePort;
import be.myrmacta.domain.overlay.model.OverlayFailure;
import be.myrmacta.domain.overlay.model.OverlayResult;
import be.myrmacta.domain.overlay.port.out.OverlayRuntimePort;
import be.myrmacta.domain.workflow.palette.BlockAttributeRules;
import be.myrmacta.infrastructure.config.TenantProperties;
import java.util.Map;
import org.flowable.bpmn.model.ServiceTask;
import org.flowable.common.engine.api.FlowableException;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * TODO §163 (D-OVERLAY-BPMN) — brique « Appeler un overlay » : appelle un module WebAssembly signé, installé par
 * l'administrateur de l'instance, avec une entrée calculée par une expression métier bornée.
 *
 * <p>Attributs <b>littéraux seulement</b> (jamais une variable de même nom : une variable posée à l'exécution ne choisit ni
 * l'overlay, ni l'entrée, ni la variable écrite) : {@code overlayId}, {@code overlayInput} (expression, évaluée sur le même
 * document racine borné que « Évaluer une expression » : champs sensibles exclus) et {@code overlayResult} (nom de variable).
 *
 * <p>Résultat : l'objet JSON rendu par l'overlay, relu strictement (objet, sans clé en double, sans reste) et borné à
 * {@link #MAX_RESULT_BYTES}, est posé en <b>texte</b> dans {@code <overlayResult>} ; {@code <overlayResult>Ok} vaut {@code true}
 * si et seulement si le résultat porte {@code "ok": true} (un refus de l'overlay est un résultat, qu'une passerelle lit, pas un
 * incident). Un échec de l'appel (délai, mémoire, simultanéité, trappe…) est un incident rejouable dont le message ne porte que
 * le code ; aucune entrée, sortie ni message de l'invité n'est recopié nulle part.
 *
 * <p>Les pièces déposées par l'overlay ne sont <b>pas</b> reprises par cette brique (elle n'a pas de destination pour elles) :
 * un appel qui en rend échoue, plutôt que de les perdre en silence. Toujours asynchrone, jamais multi-instance (contrôlé aussi
 * à l'exécution : un BPMN déployé sans le parseur ne l'appelle pas dans la transaction d'une complétion de tâche).
 */
@Component("overlayCallTask")
class OverlayCallDelegate implements JavaDelegate {

    /** Plus gros résultat gardé dans une variable de process (le plafond d'un overlay peut aller jusqu'à 1 Mio). */
    static final int MAX_RESULT_BYTES = 64 * 1024;

    private static final Logger LOG = LoggerFactory.getLogger(OverlayCallDelegate.class);
    private static final String DELEGATE = "overlayCallTask";

    private final OverlayRuntimePort runtime;
    private final ExpressionEnginePort engine;
    private final GetDossierUseCase getDossier;
    private final DossierTypeRepository dossierTypes;
    private final TenantProperties tenantProperties;
    private final ObjectMapper objectMapper;

    OverlayCallDelegate(
            OverlayRuntimePort runtime,
            ExpressionEnginePort engine,
            GetDossierUseCase getDossier,
            DossierTypeRepository dossierTypes,
            TenantProperties tenantProperties,
            ObjectMapper objectMapper) {
        this.runtime = runtime;
        this.engine = engine;
        this.getDossier = getDossier;
        this.dossierTypes = dossierTypes;
        this.tenantProperties = tenantProperties;
        this.objectMapper = objectMapper;
    }

    @Override
    public void execute(DelegateExecution execution) {
        requireAsynchronousSingleStep(execution);
        String activity = execution.getCurrentActivityId();
        String overlayId = DeployedActivityParameters.getLiteral(execution, "overlayId");
        String input = DeployedActivityParameters.getLiteral(execution, "overlayInput");
        String resultVariable = DeployedActivityParameters.getLiteral(execution, "overlayResult");
        if (overlayId == null || input == null || resultVariable == null) {
            throw new IllegalStateException(DELEGATE
                    + " requires the literal attributes flowable:overlayId, flowable:overlayInput and flowable:overlayResult");
        }
        // Défense en profondeur : mêmes règles de forme qu'au déploiement (un BPMN peut arriver sans passer par le parseur).
        BlockAttributeRules.validate(activity, DELEGATE,
                Map.of("overlayId", overlayId, "overlayInput", input, "overlayResult", resultVariable));

        Map<String, Object> context = BusinessExpressionContext.forExecution(
                execution, getDossier, dossierTypes, tenantProperties, objectMapper).context();
        ExpressionResult evaluated = engine.evaluate(input, context);
        if (!evaluated.defined()) {
            throw new IllegalStateException("overlayInput of " + activity + " produced no value; give it a default");
        }
        byte[] payload = objectMapper.writeValueAsBytes(evaluated.value());

        OverlayResult called;
        try {
            called = runtime.invoke(overlayId, payload);
        } catch (OverlayFailure failure) {
            throw new FlowableException(activity + ": overlay " + overlayId + " failed: " + failure.code());
        }
        if (!called.deposits().isEmpty()) {
            throw new FlowableException(activity + ": overlay " + overlayId
                    + " returned deposits, which this block does not take; the call is refused as a whole");
        }
        byte[] raw = called.result();
        JsonNode result = readResult(activity, overlayId, raw);
        // Le texte exact rendu par l'overlay (déjà validé) : une relecture/réécriture altérerait les nombres (précision, hors plage).
        execution.setVariable(resultVariable, new String(raw, java.nio.charset.StandardCharsets.UTF_8));
        execution.setVariable(resultVariable + "Ok", result.path("ok").isBoolean() && result.path("ok").booleanValue());
        LOG.debug("Overlay {} called by activity {}", overlayId, activity);
    }

    private JsonNode readResult(String activity, String overlayId, byte[] bytes) {
        JsonNode tree = null;
        if (bytes.length > 0 && bytes.length <= MAX_RESULT_BYTES) {
            try {
                tree = objectMapper.readerFor(JsonNode.class)
                        .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                        .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                        .readValue(bytes);
            } catch (RuntimeException notJson) {
                tree = null;
            }
        }
        if (tree == null || !tree.isObject()) {
            throw new FlowableException(activity + ": overlay " + overlayId + " failed: " + OverlayFailure.Code.RESULT_INVALID);
        }
        return tree;
    }

    /** Un appel d'overlay dure jusqu'à son délai : jamais dans la transaction d'une complétion de tâche ; jamais multi-instance. */
    private static void requireAsynchronousSingleStep(DelegateExecution execution) {
        if (!(execution.getCurrentFlowElement() instanceof ServiceTask task) || !task.isAsynchronous()) {
            throw new IllegalStateException("the overlay call step must be an asynchronous service task (flowable:async=\"true\")");
        }
        if (task.getLoopCharacteristics() != null) {
            throw new IllegalStateException("the overlay call step must not be multi-instance; use a multi-instance sub-process");
        }
    }
}
