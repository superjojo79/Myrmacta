package be.myrmacta.domain.reporting.usecase;

import be.myrmacta.domain.dossier.DossierTypeRights;
import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.reporting.SlaReportAccess;
import be.myrmacta.domain.reporting.model.BiExportFile;
import be.myrmacta.domain.reporting.port.in.ListBiExportsUseCase;
import be.myrmacta.domain.reporting.port.out.BiExportFileRepository;
import be.myrmacta.domain.shared.PageQuery;
import be.myrmacta.domain.shared.PageResult;
import java.util.Objects;
import java.util.Set;

public final class ListBiExportsUseCaseImpl implements ListBiExportsUseCase {

    private final BiExportFileRepository fileRepository;
    private final DossierTypeRights rights;

    public ListBiExportsUseCaseImpl(BiExportFileRepository fileRepository, DossierTypeRights rights) {
        this.fileRepository = Objects.requireNonNull(fileRepository, "fileRepository");
        this.rights = Objects.requireNonNull(rights, "rights");
    }

    @Override
    public PageResult<BiExportFile> list(String tenantId, AccessContext ctx, PageQuery query) {
        Objects.requireNonNull(query, "query");
        Set<String> viewable = SlaReportAccess.allowedTypeCodes(rights, tenantId, ctx);
        return fileRepository.page(tenantId, viewable, query);
    }
}
