package be.myrmacta.domain.dossier;

import be.myrmacta.domain.dossier.model.DossierPermission;
import be.myrmacta.domain.dossier.model.DossierTypeAclEntry;
import be.myrmacta.domain.dossier.model.DossierTypeGroupAclEntry;
import be.myrmacta.domain.dossier.port.out.DossierTypeAclRepository;
import be.myrmacta.domain.dossier.port.out.DossierTypeGroupAclRepository;
import be.myrmacta.domain.user.port.in.UserGroupsUseCase;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Droits effectifs d'un utilisateur sur les types de dossier : union de ses droits personnels et de ceux de ses groupes.
 * Seule voie de lecture des ACL de type : un lecteur qui ne consulterait que les droits personnels serait incohérent.
 * Les rôles globaux (administrateurs) restent à la charge de l'appelant.
 */
public final class DossierTypeRights {

    private final DossierTypeAclRepository personal;
    private final DossierTypeGroupAclRepository byGroup;
    private final UserGroupsUseCase groups;

    public DossierTypeRights(DossierTypeAclRepository personal, DossierTypeGroupAclRepository byGroup,
            UserGroupsUseCase groups) {
        this.personal = Objects.requireNonNull(personal, "personal");
        this.byGroup = Objects.requireNonNull(byGroup, "byGroup");
        this.groups = Objects.requireNonNull(groups, "groups");
    }

    public boolean allows(String tenantId, String dossierTypeCode, String userId, DossierPermission required) {
        boolean own = personal.find(tenantId, dossierTypeCode, userId)
                .map(entry -> entry.permission().implies(required))
                .orElse(false);
        if (own) {
            return true;
        }
        // Seuls les groupes qui ont ce droit sur le type sont lus : ce contrôle est répété tâche par tâche.
        Set<String> granted = byGroup.findByType(tenantId, dossierTypeCode).stream()
                .filter(entry -> entry.permission().implies(required))
                .map(DossierTypeGroupAclEntry::groupCode)
                .collect(Collectors.toSet());
        return !granted.isEmpty() && groups.belongsToAny(userId, granted);
    }

    /** Codes des types que l'utilisateur peut au moins consulter. */
    public Set<String> viewableTypes(String tenantId, String userId) {
        Set<String> codes = new HashSet<>();
        for (DossierTypeAclEntry entry : personal.findBySubject(tenantId, userId)) {
            if (entry.permission().implies(DossierPermission.VIEW)) {
                codes.add(entry.dossierTypeCode());
            }
        }
        Set<String> memberOf = groups.groupsOf(userId);
        if (!memberOf.isEmpty()) {
            for (DossierTypeGroupAclEntry entry : byGroup.findByGroups(tenantId, memberOf)) {
                if (entry.permission().implies(DossierPermission.VIEW)) {
                    codes.add(entry.dossierTypeCode());
                }
            }
        }
        return Set.copyOf(codes);
    }
}
