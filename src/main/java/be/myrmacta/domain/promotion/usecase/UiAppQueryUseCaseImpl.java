package be.myrmacta.domain.promotion.usecase;

import be.myrmacta.domain.promotion.model.UiAppFiles;
import be.myrmacta.domain.promotion.port.in.UiAppQueryUseCase;
import be.myrmacta.domain.promotion.port.out.UiAppRepository;
import java.util.Objects;

public final class UiAppQueryUseCaseImpl implements UiAppQueryUseCase {

    private final String tenantId;
    private final UiAppRepository repository;

    public UiAppQueryUseCaseImpl(String tenantId, UiAppRepository repository) {
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId");
        this.repository = Objects.requireNonNull(repository, "repository");
    }

    @Override
    public boolean exists(String appId) {
        return UiAppFiles.isValidId(appId) && repository.exists(tenantId, appId);
    }
}
