package be.myrmacta.domain.dossier.usecase;

import be.myrmacta.domain.dossier.DossierTypeRights;
import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.AccessDeniedException;
import be.myrmacta.domain.dossier.model.DossierListItem;
import be.myrmacta.domain.dossier.model.FieldCondition;
import be.myrmacta.domain.dossier.model.DossierFigures;
import be.myrmacta.domain.dossier.model.FieldDefinition;
import be.myrmacta.domain.dossier.model.FieldType;
import be.myrmacta.domain.dossier.model.InvalidDossierSearchException;
import be.myrmacta.domain.dossier.model.DossierPage;
import be.myrmacta.domain.dossier.model.DossierSort;
import be.myrmacta.domain.dossier.model.DossierType;
import be.myrmacta.domain.dossier.model.SearchDossiersQuery;
import be.myrmacta.domain.dossier.port.in.SearchDossiersUseCase;
import be.myrmacta.domain.dossier.port.out.DossierSearchPort;
import be.myrmacta.domain.dossier.port.out.DossierTypeRepository;
import java.math.BigDecimal;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

public final class SearchDossiersUseCaseImpl implements SearchDossiersUseCase {

    private final DossierSearchPort searchPort;
    private final DossierTypeRights rights;
    private final DossierTypeRepository typeRepository;

    public SearchDossiersUseCaseImpl(
            DossierSearchPort searchPort,
            DossierTypeRights rights,
            DossierTypeRepository typeRepository) {
        this.searchPort = Objects.requireNonNull(searchPort, "searchPort");
        this.rights = Objects.requireNonNull(rights, "rights");
        this.typeRepository = Objects.requireNonNull(typeRepository, "typeRepository");
    }

    @Override
    public DossierPage search(String tenantId, SearchDossiersQuery query, AccessContext ctx) {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(query, "query");
        Objects.requireNonNull(ctx, "ctx");

        return switch (ctx) {
            case AccessContext.System ignored -> searchUnrestricted(tenantId, query);
            case AccessContext.Service ignored -> throw new AccessDeniedException(
                    "Service context cannot access dossiers");
            case AccessContext.External ignored -> throw new AccessDeniedException(
                    "External portal context cannot access dossiers");
            case AccessContext.User user -> searchForUser(tenantId, query, user);
        };
    }

    private DossierPage searchForUser(String tenantId, SearchDossiersQuery query, AccessContext.User user) {
        if (isUnrestricted(user)) {
            return searchUnrestricted(tenantId, query);
        }

        Set<String> visibleCodes = visibleCodes(tenantId, user);
        if (visibleCodes.isEmpty()) {
            return DossierPage.empty(query.page(), query.size());
        }

        String typeFilter = query.dossierTypeCode();
        if (typeFilter != null && !visibleCodes.contains(typeFilter)) {
            return DossierPage.empty(query.page(), query.size());
        }

        Set<String> restricted = typeFilter == null ? visibleCodes : Set.of(typeFilter);
        // Revue D2 M1 : les filtres ne sont validés (donc le schéma du type n'est révélé) qu'APRÈS le contrôle de périmètre —
        // un appelant sans droit sur le type reçoit une page vide, jamais un message qui décrit ses champs.
        DossierPage page = searchPort.search(
                tenantId,
                DossierSearchPort.Filter.restricted(query.status(), restricted, query.referencePrefix())
                        .withFieldPredicates(fieldPredicates(tenantId, query))
                        .withScope(query.scope())
                        .sortedBy(order(tenantId, query)),
                query.page(),
                query.size());
        return withLabels(tenantId, page);
    }

    private DossierPage searchUnrestricted(String tenantId, SearchDossiersQuery query) {
        Set<String> typeCodes = query.dossierTypeCode() == null ? null : Set.of(query.dossierTypeCode());
        DossierSearchPort.Filter filter = typeCodes == null
                ? DossierSearchPort.Filter.unrestricted(query.status(), query.referencePrefix())
                : DossierSearchPort.Filter.restricted(
                        query.status(), typeCodes, query.referencePrefix());
        return withLabels(tenantId, searchPort.search(
                tenantId,
                filter.withFieldPredicates(fieldPredicates(tenantId, query)).withScope(query.scope()).sortedBy(order(tenantId, query)),
                query.page(), query.size()));
    }

    /** §178 — au-delà, le chiffre est refusé plutôt que tronqué en silence. */
    static final int MAX_GROUPS = 1000;

    @Override
    public DossierFigures aggregate(String tenantId, SearchDossiersQuery query, String groupBy, String sumField, AccessContext ctx) {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(query, "query");
        Objects.requireNonNull(ctx, "ctx");
        String typeCode = query.dossierTypeCode();
        if (typeCode == null) {
            throw new InvalidDossierSearchException("an aggregate needs a dossierTypeCode");
        }
        // les droits d'abord : un appelant sans droit sur le type n'apprend rien de ses champs
        switch (ctx) {
            case AccessContext.System ignored -> { }
            case AccessContext.User user -> {
                if (!isUnrestricted(user) && !visibleCodes(tenantId, user).contains(typeCode)) {
                    return DossierFigures.empty();
                }
            }
            case AccessContext.Service ignored -> throw new AccessDeniedException("Service context cannot access dossiers");
            case AccessContext.External ignored -> throw new AccessDeniedException("External portal context cannot access dossiers");
        }
        DossierType type = typeRepository.findByCode(tenantId, typeCode)
                .orElseThrow(() -> new InvalidDossierSearchException("unknown dossier type: " + typeCode));
        if (groupBy != null) {
            requireFigureField(type, groupBy, EnumSet.of(FieldType.SELECT, FieldType.BOOLEAN, FieldType.DATE));
        }
        if (sumField != null) {
            requireFigureField(type, sumField, EnumSet.of(FieldType.NUMBER));
        }
        DossierSearchPort.Filter filter = DossierSearchPort.Filter
                .restricted(query.status(), Set.of(typeCode), query.referencePrefix())
                .withFieldPredicates(fieldPredicates(tenantId, query))
                .withScope(query.scope());
        List<DossierFigures.Group> groups = searchPort.aggregate(tenantId, filter, groupBy, sumField, MAX_GROUPS + 1);
        if (groups.size() > MAX_GROUPS) {
            throw new InvalidDossierSearchException("too many groups");
        }
        BigDecimal total = groups.stream().map(DossierFigures.Group::value).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new DossierFigures(total, groupBy == null ? List.of() : groups);
    }

    /** Un chiffre ne doit rien dire d'un champ sensible : ni regroupement ni somme dessus. */
    private static void requireFigureField(DossierType type, String name, Set<FieldType> allowed) {
        boolean usable = type.fieldDefinitions().stream()
                .anyMatch(d -> d.name().equals(name) && !d.isSensitive() && allowed.contains(d.type()));
        if (!usable) {
            throw new InvalidDossierSearchException("field '" + name + "' cannot be used in this aggregate");
        }
    }

    private static boolean isUnrestricted(AccessContext.User user) {
        return user.hasRole("TENANT_ADMIN") || user.hasRole("WORKFLOW_ADMIN") || user.hasRole("API_SERVICE");
    }

    private Set<String> visibleCodes(String tenantId, AccessContext.User user) {
        return rights.viewableTypes(tenantId, user.userId());
    }

    private DossierPage withLabels(String tenantId, DossierPage page) {
        if (page.content().isEmpty()) {
            return page;
        }
        Map<String, String> labels = typeRepository.findAll(tenantId).stream()
                .collect(Collectors.toMap(DossierType::code, DossierType::label, (a, b) -> a));
        List<DossierListItem> labeled = page.content().stream()
                .map(item -> item.withDossierTypeLabel(labels.getOrDefault(item.dossierTypeCode(), "")))
                .toList();
        return new DossierPage(
                labeled, page.page(), page.size(), page.totalElements(), page.totalPages());
    }

    /**
     * §185 — trier sur un champ range les dossiers par sa valeur, donc la révèle : mêmes champs que la recherche (cherchables,
     * non sensibles), quel que soit le rôle. À n'appeler qu'après le contrôle de périmètre.
     */
    private DossierSearchPort.Order order(String tenantId, SearchDossiersQuery query) {
        DossierSort sort = query.sort();
        if (sort == null) {
            return null;
        }
        DossierSearchPort.Order.Target builtin = switch (sort.by()) {
            case "reference" -> DossierSearchPort.Order.Target.REFERENCE;
            case "createdAt" -> DossierSearchPort.Order.Target.CREATED_AT;
            case "status" -> DossierSearchPort.Order.Target.STATUS;
            default -> null;
        };
        if (builtin != null) {
            return new DossierSearchPort.Order(builtin, null, sort.ascending());
        }
        if (!sort.by().startsWith("fields.") || query.dossierTypeCode() == null) {
            throw new InvalidDossierSearchException("unsupported sort");
        }
        String name = sort.by().substring("fields.".length());
        FieldDefinition def = typeRepository.findByCode(tenantId, query.dossierTypeCode())
                .flatMap(type -> type.fieldDefinitions().stream().filter(d -> d.name().equals(name)).findFirst())
                .filter(d -> d.isSearchable() && !d.isSensitive())
                .orElseThrow(() -> new InvalidDossierSearchException("field '" + name + "' cannot be sorted on"));
        return new DossierSearchPort.Order(
                def.type() == FieldType.NUMBER ? DossierSearchPort.Order.Target.NUMBER_FIELD : DossierSearchPort.Order.Target.TEXT_FIELD,
                name, sort.ascending());
    }

    // ---- TODO §81 (D2) : critères sur champs dynamiques cherchables ----

    private static final java.util.regex.Pattern PLAIN_DECIMAL = java.util.regex.Pattern.compile("-?[0-9]{1,30}(\\.[0-9]{1,15})?");

    private List<DossierSearchPort.FieldPredicate> fieldPredicates(String tenantId, SearchDossiersQuery query) {
        List<FieldCondition> conditions = query.fieldConditions();
        if (conditions.isEmpty()) {
            return List.of();
        }
        // D-RECH-GUARD : un filtre sur champ dynamique exige un cadrage — ici, le type de dossier (le schéma qui fait foi).
        if (query.dossierTypeCode() == null) {
            throw new InvalidDossierSearchException("field filters need a dossierTypeCode: they are resolved against its schema");
        }
        DossierType type = typeRepository.findByCode(tenantId, query.dossierTypeCode())
                .orElseThrow(() -> new InvalidDossierSearchException("unknown dossier type: " + query.dossierTypeCode()));
        List<DossierSearchPort.FieldPredicate> predicates = new java.util.ArrayList<>();
        for (FieldCondition c : conditions) {
            FieldDefinition def = type.fieldDefinitions().stream()
                    .filter(d -> d.name().equals(c.field()))
                    .findFirst()
                    .orElseThrow(() -> new InvalidDossierSearchException(
                            "field '" + c.field() + "' is not defined on type " + type.code()));
            if (!def.isSearchable() || def.isSensitive()) {
                throw new InvalidDossierSearchException("field '" + c.field() + "' is not searchable");
            }
            predicates.add(toPredicate(def, c));
        }
        return predicates;
    }

    private static DossierSearchPort.FieldPredicate toPredicate(FieldDefinition def, FieldCondition c) {
        Set<FieldCondition.Op> allowed = switch (def.type()) {
            case STRING -> EnumSet.of(FieldCondition.Op.EQ, FieldCondition.Op.IN, FieldCondition.Op.PREFIX,
                    FieldCondition.Op.CONTAINS);
            case SELECT -> EnumSet.of(FieldCondition.Op.EQ, FieldCondition.Op.IN);
            case NUMBER, DATE -> EnumSet.of(FieldCondition.Op.EQ, FieldCondition.Op.GTE, FieldCondition.Op.LTE);
            case BOOLEAN -> EnumSet.of(FieldCondition.Op.EQ);
            default -> throw new InvalidDossierSearchException("field '" + def.name() + "' is not searchable");
        };
        if (!allowed.contains(c.op())) {
            throw new InvalidDossierSearchException("operator " + c.op() + " is not supported on " + def.type() + " field '"
                    + def.name() + "' (allowed: " + allowed + ")");
        }
        DossierSearchPort.Kind kind;
        List<Object> values = new java.util.ArrayList<>();
        switch (def.type()) {
            case NUMBER -> {
                kind = DossierSearchPort.Kind.NUMBER;
                for (String v : c.values()) {
                    String t = v.strip();
                    if (!PLAIN_DECIMAL.matcher(t).matches()) {
                        throw new InvalidDossierSearchException("'" + v + "' is not a plain decimal number (field '" + def.name() + "')");
                    }
                    values.add(new java.math.BigDecimal(t));
                }
            }
            case BOOLEAN -> {
                kind = DossierSearchPort.Kind.BOOLEAN;
                String t = c.values().get(0).strip();
                if (!"true".equals(t) && !"false".equals(t)) {
                    throw new InvalidDossierSearchException("a boolean filter takes true or false (field '" + def.name() + "')");
                }
                values.add(Boolean.valueOf(t));
            }
            case DATE -> {
                kind = DossierSearchPort.Kind.TEXT;
                for (String v : c.values()) {
                    try {
                        values.add(java.time.LocalDate.parse(v.strip()).toString());
                    } catch (java.time.format.DateTimeParseException e) {
                        throw new InvalidDossierSearchException("'" + v + "' is not an ISO date (yyyy-MM-dd) (field '" + def.name() + "')");
                    }
                }
            }
            case SELECT -> {
                kind = DossierSearchPort.Kind.TEXT;
                for (String v : c.values()) {
                    if (!def.options().contains(v)) {
                        throw new InvalidDossierSearchException("'" + v + "' is not an option of field '" + def.name() + "'");
                    }
                    values.add(v);
                }
            }
            default -> {
                kind = DossierSearchPort.Kind.TEXT;
                values.addAll(c.values());
            }
        }
        return new DossierSearchPort.FieldPredicate(def.name(), kind, c.op(), values);
    }
}
