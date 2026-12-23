package be.myrmacta.infrastructure.persistence.dossier;

import be.myrmacta.domain.dossier.model.DossierFigures;
import be.myrmacta.domain.dossier.model.DossierListItem;
import be.myrmacta.domain.dossier.model.DossierPage;
import be.myrmacta.domain.dossier.model.DossierStatus;
import be.myrmacta.domain.dossier.port.out.DossierSearchPort;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class JpaDossierSearchAdapter implements DossierSearchPort {

    private final SpringDataDossierRepository repository;
    private final EntityManager entityManager;

    public JpaDossierSearchAdapter(SpringDataDossierRepository repository, EntityManager entityManager) {
        this.repository = repository;
        this.entityManager = entityManager;
    }

    @Override
    @Transactional(readOnly = true)
    public DossierPage search(String tenantId, Filter filter, int page, int size) {
        Specification<DossierJpaEntity> spec = DossierSpecifications.forSearch(tenantId, filter);
        long total = repository.count(spec);
        if (total == 0) {
            return DossierPage.empty(page, size);
        }

        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Object[]> cq = cb.createQuery(Object[].class);
        Root<DossierJpaEntity> root = cq.from(DossierJpaEntity.class);
        cq.multiselect(
                root.get("id"),
                root.get("reference"),
                root.get("label"),
                root.get("dossierTypeCode"),
                root.get("status"),
                root.get("createdAt"),
                root.get("updatedAt"));
        Predicate predicate = spec.toPredicate(root, cq, cb);
        if (predicate != null) {
            cq.where(predicate);
        }
        cq.orderBy(DossierSpecifications.orderBy(tenantId, filter.order(), root, cq, cb));

        TypedQuery<Object[]> query = entityManager.createQuery(cq);
        // Long multiplication first: page/size are validated by SearchDossiersQuery to keep this
        // in-range, but computing in int would silently wrap before that guarantee could help.
        query.setFirstResult(Math.toIntExact((long) page * size));
        query.setMaxResults(size);
        List<DossierListItem> content = query.getResultList().stream()
                .map(JpaDossierSearchAdapter::toItem)
                .toList();
        return DossierPage.of(content, page, size, total);
    }

    @Override
    @Transactional(readOnly = true)
    public MatchSummary findOpenMatches(
            String tenantId, String dossierTypeCode, List<FieldPredicate> predicates, UUID excludeDossierId) {
        Specification<DossierJpaEntity> spec = DossierSpecifications.forOpenMatches(
                tenantId, dossierTypeCode, predicates, excludeDossierId);
        long total = repository.count(spec);
        if (total == 0) {
            return MatchSummary.none();
        }
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<String> cq = cb.createQuery(String.class);
        Root<DossierJpaEntity> root = cq.from(DossierJpaEntity.class);
        cq.select(root.get("reference"));
        cq.where(spec.toPredicate(root, cq, cb));
        cq.orderBy(cb.asc(root.get("createdAt")), cb.asc(root.get("id")));
        String first = entityManager.createQuery(cq).setMaxResults(1).getSingleResult();
        return new MatchSummary(total, first);
    }

    @Override
    @Transactional(readOnly = true)
    public List<DossierFigures.Group> aggregate(String tenantId, Filter filter, String groupBy, String sumField, int limit) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Object[]> cq = cb.createQuery(Object[].class);
        Root<DossierJpaEntity> root = cq.from(DossierJpaEntity.class);
        cq.where(DossierSpecifications.forSearch(tenantId, filter).toPredicate(root, cq, cb));
        Expression<?> value = sumField == null
                ? cb.count(root)
                : cb.sum(cb.function("flow_jsonb_number", BigDecimal.class, root.get("fields"), cb.literal(sumField)));
        if (groupBy == null) {
            cq.multiselect(cb.literal(""), value);
        } else {
            Expression<String> key = cb.function("flow_jsonb_scalar", String.class, root.get("fields"), cb.literal(groupBy));
            cq.multiselect(key, value);
            cq.groupBy(key);
            cq.orderBy(cb.asc(key));
        }
        // sans valeur et valeur vide forment un seul groupe
        Map<String, BigDecimal> groups = new LinkedHashMap<>();
        for (Object[] row : entityManager.createQuery(cq).setMaxResults(limit).getResultList()) {
            groups.merge(row[0] == null ? "" : (String) row[0], decimal(row[1]), BigDecimal::add);
        }
        return groups.entrySet().stream().map(g -> new DossierFigures.Group(g.getKey(), g.getValue())).toList();
    }

    private static BigDecimal decimal(Object value) {
        return value == null ? BigDecimal.ZERO : new BigDecimal(value.toString());
    }

    private static DossierListItem toItem(Object[] row) {
        return new DossierListItem(
                (UUID) row[0],
                (String) row[1],
                (String) row[2],
                (String) row[3],
                "",
                (DossierStatus) row[4],
                (Instant) row[5],
                (Instant) row[6]);
    }
}
