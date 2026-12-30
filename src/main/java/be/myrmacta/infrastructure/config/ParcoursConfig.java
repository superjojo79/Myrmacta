package be.myrmacta.infrastructure.config;

import be.myrmacta.domain.dossier.TenantAdminGuard;
import be.myrmacta.domain.parcours.port.in.CompileParcoursUseCase;
import be.myrmacta.domain.parcours.port.in.ManageParcoursUseCase;
import be.myrmacta.domain.parcours.port.out.ConnectorRequestParser;
import be.myrmacta.domain.parcours.port.out.ParcoursRepository;
import be.myrmacta.domain.parcours.usecase.CompileParcoursUseCaseImpl;
import be.myrmacta.domain.parcours.usecase.ManageParcoursUseCaseImpl;
import be.myrmacta.domain.workflow.port.in.ProposeDraftUseCase;
import be.myrmacta.domain.workflow.port.out.TaskQuestionSchemaRepository;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** TODO §88 (LC5) — concepteur de parcours : gestion et compilation en brouillon BPMN. */
@Configuration
class ParcoursConfig {

    @Bean
    ConnectorRequestParser connectorRequestParser(be.myrmacta.domain.expression.port.out.ExpressionEnginePort engine) {
        // relecture #315 (N8) : la requête d'un parcours passe la validation bornée du moteur d'expressions,
        // comme toute autre expression — regex et bornes de profondeur comprises, sans dupliquer les règles
        return new be.myrmacta.infrastructure.expression.JsonataConnectorRequestParser(engine);
    }

    @Bean
    ManageParcoursUseCase manageParcoursUseCase(TenantProperties tenantProperties, TenantAdminGuard guard,
            ParcoursRepository repository, ConnectorRequestParser requestParser) {
        return new ManageParcoursUseCaseImpl(tenantProperties.id(), Clock.systemUTC(), guard, repository, requestParser);
    }

    @Bean
    CompileParcoursUseCase compileParcoursUseCase(
            TenantProperties tenantProperties,
            TenantAdminGuard guard,
            ParcoursRepository repository,
            ProposeDraftUseCase propose,
            TaskQuestionSchemaRepository schemas,
            be.myrmacta.domain.workflow.port.out.WorkflowTypeConfigRepository workflowConfigs,
            ConnectorRequestParser requestParser) {
        return new CompileParcoursUseCaseImpl(
                tenantProperties.id(), Clock.systemUTC(), guard, repository, propose, schemas, workflowConfigs, requestParser);
    }
}
