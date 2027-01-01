package be.myrmacta.infrastructure.flowable;

import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.DossierNotFoundException;
import be.myrmacta.domain.dossier.port.in.GetDossierUseCase;
import be.myrmacta.domain.dossier.port.out.DossierTypeRepository;
import be.myrmacta.domain.expression.model.ExpressionResult;
import be.myrmacta.domain.expression.port.out.ExpressionEnginePort;
import be.myrmacta.domain.overlay.model.OverlayFailure;
import be.myrmacta.domain.overlay.model.OverlayPieceRefusedException;
import be.myrmacta.domain.overlay.model.OverlayResult;
import be.myrmacta.domain.overlay.port.in.RetrieveOverlayPiecesUseCase;
import be.myrmacta.domain.overlay.port.out.OverlayRuntimePort;
import be.myrmacta.domain.workflow.palette.BlockAttributeRules;
import be.myrmacta.infrastructure.config.TenantProperties;
import java.util.Map;
import java.util.UUID;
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
 * <p>TODO §200 (D-OVERLAY-PIECES) — les pièces déposées dans la zone de transit sont reprises comme éléments
 * {@code ATTACHMENT} du dossier désigné par la variable de processus {@code dossierId}, seulement quand le résultat porte
 * {@code "ok": true} : toutes ou aucune, et sans doublon si le job est rejoué. Un résultat {@code ok} différent de
 * {@code true} jette la zone de transit (les pièces restent en mémoire, rien n'est écrit) ; un échec de l'appel, un
 * résultat invalide ou une pièce refusée ne laisse rien. Le dossier est requis dès qu'il y a des pièces à reprendre.
 * Toujours asynchrone, jamais multi-instance (contrôlé aussi à l'exécution : un BPMN déployé sans le parseur ne
 * l'appelle pas dans la transaction d'une complétion de tâche).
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
    private final RetrieveOverlayPiecesUseCase pieces;

    OverlayCallDelegate(
            OverlayRuntimePort runtime,
            ExpressionEnginePort engine,
            GetDossierUseCase getDossier,
            DossierTypeRepository dossierTypes,
            TenantProperties tenantProperties,
            ObjectMapper objectMapper,
            RetrieveOverlayPiecesUseCase pieces) {
        this.runtime = runtime;
        this.engine = engine;
        this.getDossier = getDossier;
        this.dossierTypes = dossierTypes;
        this.tenantProperties = tenantProperties;
        this.objectMapper = objectMapper;
        this.pieces = pieces;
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
        validateDossierVariableIfPresent(execution, activity, overlayId);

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
        byte[] raw = called.result();
        JsonNode result = readResult(activity, overlayId, raw);
        boolean ok = result.path("ok").isBoolean() && result.path("ok").booleanValue();
        if (ok && !called.deposits().isEmpty()) {
            retrievePieces(execution, activity, overlayId, called);
        }
        // Le texte exact rendu par l'overlay (déjà validé) : une relecture/réécriture altérerait les nombres (précision, hors plage).
        execution.setVariable(resultVariable, new String(raw, java.nio.charset.StandardCharsets.UTF_8));
        execution.setVariable(resultVariable + "Ok", ok);
        LOG.debug("Overlay {} called by activity {}", overlayId, activity);
    }

    /**
     * Variable plateforme {@code dossierId} : quand elle est présente, un UUID mal formé ou un dossier inconnu
     * devient l'incident fixe {@code DOSSIER_UNAVAILABLE} avant toute évaluation ou appel, sans recopier l'UUID.
     * L'absence de la variable reste tolérée pour un appel sans dépôt ; la reprise des pièces l'exige.
     */
    private void validateDossierVariableIfPresent(DelegateExecution execution, String activity, String overlayId) {
        Object raw = execution.getVariable("dossierId");
        if (raw == null) {
            return;
        }
        UUID dossierId;
        try {
            dossierId = raw instanceof UUID uuid ? uuid : UUID.fromString(raw.toString());
        } catch (IllegalArgumentException notAnId) {
            throw dossierUnavailable(activity, overlayId);
        }
        try {
            getDossier.get(dossierId, AccessContext.system("flowable-expression"));
        } catch (DossierNotFoundException unavailable) {
            throw dossierUnavailable(activity, overlayId);
        }
    }

    private static FlowableException dossierUnavailable(String activity, String overlayId) {
        return new FlowableException(activity + ": overlay " + overlayId + " failed: DOSSIER_UNAVAILABLE");
    }

    /** Reprise tout ou rien des pièces : un incident rejouable, dont le message ne recopie ni nom ni contenu de pièce. */
    private void retrievePieces(DelegateExecution execution, String activity, String overlayId, OverlayResult called) {
        UUID dossierId;
        try {
            Object raw = execution.getVariable("dossierId");
            dossierId = raw == null ? null : UUID.fromString(raw.toString());
        } catch (IllegalArgumentException notAnId) {
            dossierId = null;
        }
        String processInstanceId = execution.getProcessInstanceId();
        String executionId = execution.getId();
        if (dossierId == null || processInstanceId == null || executionId == null) {
            throw dossierUnavailable(activity, overlayId);
        }
        try {
            pieces.retrieve(new RetrieveOverlayPiecesUseCase.RetrieveCommand(
                    dossierId, processInstanceId, executionId, activity, overlayId, called.deposits()));
        } catch (OverlayPieceRefusedException refused) {
            LOG.warn("Overlay {} pieces refused by activity {}: {}", overlayId, activity, refused.code());
            throw new FlowableException(activity + ": overlay " + overlayId + " failed: " + OverlayFailure.Code.DEPOSIT_REFUSED);
        } catch (DossierNotFoundException notFound) {
            throw dossierUnavailable(activity, overlayId);
        } catch (RuntimeException failure) {
            LOG.warn("Overlay {} pieces could not be stored by activity {} ({})", overlayId, activity, failure.getClass().getSimpleName());
            throw new FlowableException(activity + ": overlay " + overlayId + " failed: PIECES_NOT_STORED");
        }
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
