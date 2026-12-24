package be.myrmacta.infrastructure.flowable;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.document.model.DocumentRenderException;
import be.myrmacta.domain.document.model.DocumentStepFailedException;
import be.myrmacta.domain.document.model.TemplateNotFoundException;
import be.myrmacta.domain.document.model.TemplateResolutionRequest;
import be.myrmacta.domain.document.port.in.GenerateDocumentUseCase;
import be.myrmacta.domain.document.port.out.DocumentStoragePort;
import be.myrmacta.infrastructure.config.TenantProperties;
import be.myrmacta.infrastructure.document.ThymeleafHtmlTemplateProcessor;
import java.util.HashMap;
import java.util.Map;
import org.flowable.engine.delegate.DelegateExecution;
import org.junit.jupiter.api.Test;

class DocumentGenerationTaskTest {

    @Test
    void execute_generatesStoresAndSetsVariable() {
        GenerateDocumentUseCase generate = mock(GenerateDocumentUseCase.class);
        DocumentStoragePort storage = mock(DocumentStoragePort.class);
        DocumentGenerationTask task =
                new DocumentGenerationTask(new TenantProperties("tenant_dev"), generate, storage);
        DelegateExecution execution = mock(DelegateExecution.class);
        Map<String, Object> vars = new HashMap<>();
        vars.put("documentType", "contrat");
        vars.put("title", "Hi");
        when(execution.getVariables()).thenReturn(vars);
        when(execution.getVariable("documentType")).thenReturn("contrat");
        when(execution.getVariable("documentVariant")).thenReturn(null);
        when(execution.getVariable("documentLocale")).thenReturn(null);
        when(generate.generate(any())).thenReturn("%PDF".getBytes());
        when(storage.store(eq("tenant_dev"), eq("application/pdf"), any())).thenReturn("tenant_dev/a.pdf");

        task.execute(execution);

        verify(storage).store(eq("tenant_dev"), eq("application/pdf"), any());
        verify(execution).setVariable("generatedDocumentId", "tenant_dev/a.pdf");
    }

    /** Registre §191 : un modèle qui ne se rend pas nomme le document et la variable, au lieu d'une erreur interne. */
    @Test
    void execute_templateNamingAnUnknownVariable_failsTheStepWithTheReason() {
        var processor = new ThymeleafHtmlTemplateProcessor();
        GenerateDocumentUseCase generate = command ->
                processor.process("<p th:text=\"${absente}\">x</p>", Map.of("secret", "valeur-sensible")).getBytes();

        assertThatThrownBy(() -> run(generate))
                .isInstanceOf(DocumentStepFailedException.class)
                .hasMessage("documentType contrat: Unknown template variable: absente");
    }

    @Test
    void execute_otherRenderingFailure_doesNotCopyItsMessage() {
        GenerateDocumentUseCase generate = command -> {
            throw new DocumentRenderException("PDF rendering failed: valeur-sensible");
        };

        assertThatThrownBy(() -> run(generate))
                .isInstanceOf(DocumentStepFailedException.class)
                .hasMessage("documentType contrat: the document could not be rendered");
    }

    @Test
    void execute_templateNotFound_failsTheStep() {
        GenerateDocumentUseCase generate = command -> {
            throw new TemplateNotFoundException(new TemplateResolutionRequest("contrat", null, null));
        };

        assertThatThrownBy(() -> run(generate))
                .isInstanceOf(DocumentStepFailedException.class)
                .hasMessageStartingWith("documentType contrat: ").hasMessageContaining("contrat");
    }

    private static void run(GenerateDocumentUseCase generate) {
        DelegateExecution execution = mock(DelegateExecution.class);
        when(execution.getVariables()).thenReturn(new HashMap<>(Map.of("documentType", "contrat")));
        when(execution.getVariable("documentType")).thenReturn("contrat");
        new DocumentGenerationTask(new TenantProperties("tenant_dev"), generate, mock(DocumentStoragePort.class))
                .execute(execution);
    }

    @Test
    void execute_missingDocumentType_fails() {
        DocumentGenerationTask task = new DocumentGenerationTask(
                new TenantProperties("tenant_dev"),
                mock(GenerateDocumentUseCase.class),
                mock(DocumentStoragePort.class));
        DelegateExecution execution = mock(DelegateExecution.class);
        when(execution.getVariable("documentType")).thenReturn(null);
        assertThatThrownBy(() -> task.execute(execution)).isInstanceOf(IllegalArgumentException.class);
    }
}
