package be.myrmacta.infrastructure.persistence.dossier;

import be.myrmacta.domain.dossier.model.DossierScope;
import be.myrmacta.domain.dossier.model.DossierStatus;
import be.myrmacta.domain.dossier.port.out.DossierSearchPort;
import be.myrmacta.infrastructure.persistence.workflow.DossierWorkflowLinkJpaEntity;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Nulls;
import jakarta.persistence.criteria.Order;
import java.math.BigDecimal;
import org.hibernate.query.criteria.JpaOrder;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.data.jpa.domain.Specification;

final class DossierSpecifications {

    private DossierSpecifications() {}

    static Specification<DossierJpaEntity> forSearch(String tenantId, DossierSearchPort.Filter filter) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("tenantId"), tenantId));

            if (filter.status() != null) {
                predicates.add(cb.equal(root.get("status"), filter.status()));
            }

            Set<String> typeCodes = filter.dossierTypeCodes();
            if (typeCodes != null) {
                predicates.add(root.get("dossierTypeCode").in(typeCodes));
            }

            String prefix = filter.referencePrefix();
            if (prefix != null) {
                predicates.add(cb.like(
                        cb.lower(root.get("reference")),
                        escapeLikePrefix(prefix.toLowerCase(Locale.ROOT)) + "%",
                        '\\'));
            }

            for (DossierSearchPort.FieldPredicate fp : filter.fieldPredicates()) {
                predicates.add(fieldPredicate(root.get("fields"), cb, fp));
            }

            if (!filter.scope().anyStatus().isEmpty()) {
                predicates.add(anyStatus(tenantId, filter.scope().anyStatus(), root, query, cb));
            }
            DossierScope.Mine mine = filter.scope().mine();
            if (mine != null) {
                Predicate created = cb.equal(root.get("createdBy"), mine.userId());
                predicates.add(mine.assignedDossierIds().isEmpty() ? created : cb.or(created, root.get("id").in(mine.assignedDossierIds())));
            }

            return cb.and(predicates.toArray(Predicate[]::new));
        };
    }

    /** §178 — le statut du dossier est l'un de ceux-là, ou celui de son dernier processus. */
    private static Predicate anyStatus(String tenantId, Set<String> wanted, Root<DossierJpaEntity> root, CriteriaQuery<?> query,
            CriteriaBuilder cb) {
        Subquery<Integer> latest = query.subquery(Integer.class);
        Root<DossierWorkflowLinkJpaEntity> link = latest.from(DossierWorkflowLinkJpaEntity.class);
        Subquery<Integer> last = latest.subquery(Integer.class);
        Root<DossierWorkflowLinkJpaEntity> other = last.from(DossierWorkflowLinkJpaEntity.class);
        last.select(cb.max(other.get("sequence"))).where(cb.equal(other.get("dossierId"), root.get("id")));
        latest.select(cb.literal(1)).where(
                cb.equal(link.get("tenantId"), tenantId),
                cb.equal(link.get("dossierId"), root.get("id")),
                cb.equal(link.get("sequence"), last),
                link.get("status").in(wanted));
        List<DossierStatus> own = Arrays.stream(DossierStatus.values()).filter(s -> wanted.contains(s.name())).toList();
        return own.isEmpty() ? cb.exists(latest) : cb.or(root.get("status").in(own), cb.exists(latest));
    }

    /**
     * §185 — l'ordre d'une liste : la valeur demandée (les dossiers sans valeur en dernier), puis l'identifiant pour que la
     * pagination reste stable. Sans tri : la date de mise à jour, la plus récente d'abord.
     */
    static List<Order> orderBy(String tenantId, DossierSearchPort.Order order, Root<DossierJpaEntity> root, CriteriaQuery<?> query,
            CriteriaBuilder cb) {
        Order last = cb.asc(root.get("id"));
        if (order == null) {
            return List.of(cb.desc(root.get("updatedAt")), last);
        }
        Expression<?> value = switch (order.target()) {
            case REFERENCE -> root.get("reference");
            case CREATED_AT -> root.get("createdAt");
            case STATUS -> cb.coalesce(latestProcessStatus(tenantId, root, query, cb), root.get("status").as(String.class));
            case TEXT_FIELD -> cb.function("flow_jsonb_scalar", String.class, root.get("fields"), cb.literal(order.field()));
            case NUMBER_FIELD -> cb.function("flow_jsonb_number", BigDecimal.class, root.get("fields"), cb.literal(order.field()));
        };
        Order wanted = order.ascending() ? cb.asc(value) : cb.desc(value);
        return List.of(((JpaOrder) wanted).nullPrecedence(Nulls.LAST), last);
    }

    /** Le statut du dernier processus du dossier ({@code null} sans processus) : celui qu'une interface applicative affiche. */
    private static Subquery<String> latestProcessStatus(String tenantId, Root<DossierJpaEntity> root, CriteriaQuery<?> query,
            CriteriaBuilder cb) {
        Subquery<String> latest = query.subquery(String.class);
        Root<DossierWorkflowLinkJpaEntity> link = latest.from(DossierWorkflowLinkJpaEntity.class);
        Subquery<Integer> last = latest.subquery(Integer.class);
        Root<DossierWorkflowLinkJpaEntity> other = last.from(DossierWorkflowLinkJpaEntity.class);
        last.select(cb.max(other.get("sequence"))).where(cb.equal(other.get("dossierId"), root.get("id")));
        latest.select(link.get("status")).where(
                cb.equal(link.get("tenantId"), tenantId),
                cb.equal(link.get("dossierId"), root.get("id")),
                cb.equal(link.get("sequence"), last));
        return latest;
    }

    /**
     * TODO §102 (lot B) — dossiers ouverts du type, hors {@code excludeDossierId}, qui satisfont tous les critères. Mêmes
     * prédicats de champ que la recherche D2 (containment servi par l'index GIN).
     */
    static Specification<DossierJpaEntity> forOpenMatches(
            String tenantId,
            String dossierTypeCode,
            List<DossierSearchPort.FieldPredicate> fieldPredicates,
            java.util.UUID excludeDossierId) {
        Specification<DossierJpaEntity> base = forSearch(tenantId,
                DossierSearchPort.Filter.restricted(null, Set.of(dossierTypeCode), null).withFieldPredicates(fieldPredicates));
        return base.and((root, query, cb) -> {
            Predicate open = cb.not(root.get("status").in(DossierStatus.CLOTURE, DossierStatus.ARCHIVE));
            return excludeDossierId == null ? open : cb.and(open, cb.notEqual(root.get("id"), excludeDossierId));
        });
    }

    // ---- TODO §81 (D2) : champs dynamiques (PostgreSQL jsonb ; fonctions enregistrées par DossierJsonFunctionContributor) ----

    private static final tools.jackson.databind.ObjectMapper JSON = tools.jackson.databind.json.JsonMapper.builder().build();

    /**
     * Égalité et appartenance par <b>containment</b> ({@code fields @> {...}}) : seul usage que l'index GIN
     * {@code jsonb_path_ops} sait servir. Intervalles et préfixes : extraction typée, bornée au cadrage (type de dossier).
     * Le nom du champ vient de la définition validée du type ; Hibernate écrit les littéraux
     * (nom de champ, JSON du filtre) dans le SQL en les échappant.
     */
    private static Predicate fieldPredicate(
            jakarta.persistence.criteria.Expression<?> fields,
            jakarta.persistence.criteria.CriteriaBuilder cb,
            DossierSearchPort.FieldPredicate fp) {
        return switch (fp.op()) {
            case EQ -> contains(fields, cb, fp.field(), fp.values().get(0));
            case IN -> cb.or(fp.values().stream()
                    .map(v -> contains(fields, cb, fp.field(), v))
                    .toArray(Predicate[]::new));
            case GTE, LTE -> {
                if (fp.kind() == DossierSearchPort.Kind.NUMBER) {
                    var number = cb.function("flow_jsonb_number", java.math.BigDecimal.class, fields, cb.literal(fp.field()));
                    java.math.BigDecimal bound = (java.math.BigDecimal) fp.values().get(0);
                    yield fp.op() == be.myrmacta.domain.dossier.model.FieldCondition.Op.GTE
                            ? cb.greaterThanOrEqualTo(number, bound)
                            : cb.lessThanOrEqualTo(number, bound);
                }
                var text = cb.function("flow_jsonb_text", String.class, fields, cb.literal(fp.field()));
                String bound = (String) fp.values().get(0);
                yield fp.op() == be.myrmacta.domain.dossier.model.FieldCondition.Op.GTE
                        ? cb.greaterThanOrEqualTo(text, bound)
                        : cb.lessThanOrEqualTo(text, bound);
            }
            case PREFIX, CONTAINS -> {
                var text = cb.function("flow_jsonb_text", String.class, fields, cb.literal(fp.field()));
                String start = fp.op() == be.myrmacta.domain.dossier.model.FieldCondition.Op.CONTAINS ? "%" : "";
                yield cb.like(cb.lower(text), start + escapeLikePrefix(((String) fp.values().get(0)).toLowerCase(Locale.ROOT)) + "%", '\\');
            }
        };
    }

    private static Predicate contains(
            jakarta.persistence.criteria.Expression<?> fields,
            jakarta.persistence.criteria.CriteriaBuilder cb,
            String name,
            Object value) {
        String json = JSON.writeValueAsString(java.util.Map.of(name, value));
        return cb.isTrue(cb.function("flow_jsonb_contains", Boolean.class, fields, cb.literal(json)));
    }

    /** Escape LIKE metacharacters so user input is a literal prefix. */
    static String escapeLikePrefix(String prefix) {
        return prefix
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    /** Helper for tests / clarity — status equality. */
    static Specification<DossierJpaEntity> hasStatus(DossierStatus status) {
        return (root, query, cb) -> cb.equal(root.get("status"), status);
    }
}
