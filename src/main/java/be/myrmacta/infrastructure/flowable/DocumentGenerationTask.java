package be.myrmacta.infrastructure.flowable;

import be.myrmacta.domain.document.model.DocumentRenderException;
import be.myrmacta.domain.document.model.DocumentStepFailedException;
import be.myrmacta.domain.document.model.TemplateNotFoundException;
import be.myrmacta.domain.document.model.TemplateProcessingException;
import be.myrmacta.domain.document.port.in.GenerateDocumentUseCase;
import be.myrmacta.domain.document.port.out.DocumentStoragePort;
import be.myrmacta.domain.workflow.WorkflowVariables;
import be.myrmacta.infrastructure.config.TenantProperties;
import be.myrmacta.infrastructure.document.TemplateFailureReason;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component("documentGenerationTask")
public class DocumentGenerationTask implements JavaDelegate {

    private static final Logger LOG = LoggerFactory.getLogger(DocumentGenerationTask.class);

    private final TenantProperties tenantProperties;
    private final GenerateDocumentUseCase generateDocumentUseCase;
    private final DocumentStoragePort documentStoragePort;

    public DocumentGenerationTask(
            TenantProperties tenantProperties,
            GenerateDocumentUseCase generateDocumentUseCase,
            DocumentStoragePort documentStoragePort) {
        this.tenantProperties = Objects.requireNonNull(tenantProperties, "tenantProperties");
        this.generateDocumentUseCase = Objects.requireNonNull(generateDocumentUseCase, "generateDocumentUseCase");
        this.documentStoragePort = Objects.requireNonNull(documentStoragePort, "documentStoragePort");
    }

    @Override
    public void execute(DelegateExecution execution) {
        Object documentType = DeployedActivityParameters.get(execution, WorkflowVariables.DOCUMENT_TYPE);
        if (documentType == null || documentType.toString().isBlank()) {
            throw new IllegalArgumentException("documentType variable is required");
        }
        String variant = stringOrNull(DeployedActivityParameters.get(execution, "documentVariant"));
        String locale = stringOrNull(DeployedActivityParameters.get(execution, "documentLocale"));
        Map<String, Object> variables = new HashMap<>(execution.getVariables());
        byte[] pdf = render(documentType.toString(), variant, locale, variables);
        String storageRef =
                documentStoragePort.store(tenantProperties.id(), "application/pdf", pdf);
        execution.setVariable(WorkflowVariables.GENERATED_DOCUMENT_ID, storageRef);
    }

    /** Sans cette traduction, un modèle fautif remonte en erreur interne et la tâche reste bloquée sans explication. */
    private byte[] render(String documentType, String variant, String locale, Map<String, Object> variables) {
        try {
            return generateDocumentUseCase.generate(
                    new GenerateDocumentUseCase.GenerateDocumentCommand(documentType, variant, locale, variables));
        } catch (TemplateNotFoundException missing) {
            throw failed(documentType, missing.getMessage(), missing);
        } catch (TemplateProcessingException | DocumentRenderException broken) {
            throw failed(documentType, TemplateFailureReason.of(broken).orElse("the document could not be rendered"), broken);
        }
    }

    private static DocumentStepFailedException failed(String documentType, String reason, RuntimeException cause) {
        // La cause complète n'est que dans le journal du serveur.
        LOG.warn("Document generation failed for template {}", documentType, cause);
        return new DocumentStepFailedException("documentType " + documentType + ": " + reason, cause);
    }

    private static String stringOrNull(Object value) {
        return value == null ? null : value.toString();
    }
}
