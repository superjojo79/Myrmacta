package be.myrmacta.domain.promotion.usecase;

import be.myrmacta.domain.promotion.model.UiAppAccess;
import be.myrmacta.domain.promotion.model.UiAppFiles;
import be.myrmacta.domain.promotion.model.UiAppNotFoundException;
import be.myrmacta.domain.promotion.port.in.UiAppAccessUseCase;
import be.myrmacta.domain.promotion.port.out.UiAppAccessRepository;
import be.myrmacta.domain.promotion.port.out.UiAppRepository;
import be.myrmacta.domain.user.model.UserGroup;
import be.myrmacta.domain.user.port.in.UserGroupsUseCase;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

public final class UiAppAccessUseCaseImpl implements UiAppAccessUseCase {

    private final String tenantId;
    private final UiAppRepository apps;
    private final UiAppAccessRepository access;
    private final UserGroupsUseCase groups;

    public UiAppAccessUseCaseImpl(String tenantId, UiAppRepository apps, UiAppAccessRepository access, UserGroupsUseCase groups) {
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId");
        this.apps = Objects.requireNonNull(apps, "apps");
        this.access = Objects.requireNonNull(access, "access");
        this.groups = Objects.requireNonNull(groups, "groups");
    }

    @Override
    public List<UiAppAccess> list() {
        Map<String, Set<String>> byApp = access.all(tenantId);
        return apps.versions(tenantId).entrySet().stream()
                .map(app -> new UiAppAccess(app.getKey(), app.getValue(), byApp.getOrDefault(app.getKey(), Set.of())))
                .toList();
    }

    @Override
    public UiAppAccess setGroups(String appId, Set<String> groupCodes) {
        if (!UiAppFiles.isValidId(appId) || !apps.exists(tenantId, appId)) {
            throw new UiAppNotFoundException(String.valueOf(appId));
        }
        if (groupCodes == null) {
            throw new IllegalArgumentException("groups are required");
        }
        if (groupCodes.size() > MAX_GROUPS) {
            throw new IllegalArgumentException("at most " + MAX_GROUPS + " groups per interface");
        }
        Set<String> known = new HashSet<>();
        for (UserGroup group : groups.list()) {
            known.add(group.code());
        }
        for (String code : groupCodes) {
            if (!UserGroup.isValidCode(code) || !known.contains(code)) {
                throw new IllegalArgumentException("unknown user group");
            }
        }
        Set<String> sorted = new TreeSet<>(groupCodes);
        Integer version = apps.versions(tenantId).get(appId);
        if (version == null) {
            throw new UiAppNotFoundException(appId);
        }
        access.replace(tenantId, appId, sorted);
        return new UiAppAccess(appId, version, Set.copyOf(sorted));
    }
}
