package be.myrmacta.domain.dossier.usecase;

import be.myrmacta.domain.dossier.DossierTypeRights;
import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.AccessDeniedException;
import be.myrmacta.domain.dossier.model.DossierType;
import be.myrmacta.domain.dossier.port.in.ListDossierTypesUseCase;
import be.myrmacta.domain.dossier.port.out.DossierTypeRepository;
import be.myrmacta.domain.shared.PageQuery;
import be.myrmacta.domain.shared.PageResult;
import java.util.Objects;
import java.util.Set;

public final class ListDossierTypesUseCaseImpl implements ListDossierTypesUseCase {

    private final DossierTypeRepository typeRepository;
    private final DossierTypeRights rights;

    public ListDossierTypesUseCaseImpl(
            DossierTypeRepository typeRepository,
            DossierTypeRights rights) {
        this.typeRepository = Objects.requireNonNull(typeRepository, "typeRepository");
        this.rights = Objects.requireNonNull(rights, "rights");
    }

    @Override
    public PageResult<DossierType> list(String tenantId, AccessContext ctx, PageQuery query) {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(ctx, "ctx");
        Objects.requireNonNull(query, "query");

        return switch (ctx) {
            case AccessContext.System ignored -> typeRepository.page(tenantId, null, query);
            case AccessContext.Service ignored -> throw new AccessDeniedException(
                    "Service context cannot access dossiers");
            case AccessContext.External ignored -> throw new AccessDeniedException(
                    "External portal context cannot access dossiers");
            case AccessContext.User user -> listForUser(tenantId, user, query);
        };
    }

    private PageResult<DossierType> listForUser(String tenantId, AccessContext.User user, PageQuery query) {
        if (user.hasRole("TENANT_ADMIN") || user.hasRole("WORKFLOW_ADMIN") || user.hasRole("API_SERVICE")) {
            return typeRepository.page(tenantId, null, query);
        }

        Set<String> visibleCodes = rights.viewableTypes(tenantId, user.userId());
        return typeRepository.page(tenantId, visibleCodes, query);
    }
}
