package be.myrmacta.domain.dossier.usecase;

import be.myrmacta.domain.dossier.DossierTypeRightsFixtures;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.AccessDeniedException;
import be.myrmacta.domain.dossier.model.DossierFigures;
import be.myrmacta.domain.dossier.model.DossierPermission;
import be.myrmacta.domain.dossier.model.DossierScope;
import be.myrmacta.domain.dossier.model.DossierType;
import be.myrmacta.domain.dossier.model.DossierTypeAclEntry;
import be.myrmacta.domain.dossier.model.FieldDefinition;
import be.myrmacta.domain.dossier.model.FieldType;
import be.myrmacta.domain.dossier.model.InvalidDossierSearchException;
import be.myrmacta.domain.dossier.model.SearchDossiersQuery;
import be.myrmacta.domain.dossier.port.out.DossierSearchPort;
import be.myrmacta.domain.dossier.port.out.DossierTypeAclRepository;
import be.myrmacta.domain.dossier.port.out.DossierTypeRepository;
import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** §178 — chiffres : mêmes droits que la recherche, jamais sur un champ sensible. */
class AggregateDossiersUseCaseImplTest {

    private static final String TENANT = "tenant_dev";
    private static final AccessContext ADMIN = AccessContext.user("admin", Set.of("TENANT_ADMIN"));
    private static final AccessContext MEMBER = AccessContext.user("u1", Set.of("DOSSIER_MANAGER"));

    private DossierSearchPort port;
    private DossierTypeAclRepository acl;
    private DossierTypeRepository types;
    private SearchDossiersUseCaseImpl useCase;

    @BeforeEach
    void setUp() {
        port = mock(DossierSearchPort.class);
        acl = mock(DossierTypeAclRepository.class);
        types = mock(DossierTypeRepository.class);
        useCase = new SearchDossiersUseCaseImpl(port, DossierTypeRightsFixtures.personalOnly(acl), types);
        when(types.findByCode(TENANT, "FAC")).thenReturn(Optional.of(new DossierType(UUID.randomUUID(), TENANT, "FAC", "Facture",
                "wf", true, true,
                List.of(field("choix", FieldType.SELECT, false), field("oui", FieldType.BOOLEAN, false),
                        field("jour", FieldType.DATE, false), field("texte", FieldType.STRING, false),
                        field("montant", FieldType.NUMBER, false), field("secret", FieldType.SELECT, true),
                        field("prime", FieldType.NUMBER, true)),
                null, false, null, "t", "t")));
    }

    private static FieldDefinition field(String name, FieldType type, boolean sensitive) {
        return new FieldDefinition(name, name, type, false, null, type == FieldType.SELECT ? List.of("A") : null, null, sensitive,
                null, null, null, null, null, null, false);
    }

    private static SearchDossiersQuery query(String type) {
        return SearchDossiersQuery.of(null, type, null, 0, 1);
    }

    private static DossierFigures.Group group(String key, int value) {
        return new DossierFigures.Group(key, BigDecimal.valueOf(value));
    }

    private void answers(DossierFigures.Group... groups) {
        when(port.aggregate(eq(TENANT), any(), any(), any(), anyInt())).thenReturn(List.of(groups));
    }

    @Test
    void theTotalAddsTheGroupsAndAnIndicatorHasNone() {
        answers(group("A", 2), group("B", 3));
        DossierFigures grouped = useCase.aggregate(TENANT, query("FAC"), "choix", null, ADMIN);
        assertThat(grouped.total()).isEqualByComparingTo("5");
        assertThat(grouped.groups()).containsExactly(group("A", 2), group("B", 3));
        answers(group("", 7));
        DossierFigures indicator = useCase.aggregate(TENANT, query("FAC"), null, "montant", ADMIN);
        assertThat(indicator.total()).isEqualByComparingTo("7");
        assertThat(indicator.groups()).isEmpty();
    }

    @Test
    void thePortReceivesTheTypeAndTheRestriction() {
        answers();
        DossierScope scope = new DossierScope(Set.of("TRANSMISE"), null);
        useCase.aggregate(TENANT, query("FAC").within(scope), "jour", "montant", ADMIN);
        ArgumentCaptor<DossierSearchPort.Filter> filter = ArgumentCaptor.forClass(DossierSearchPort.Filter.class);
        verify(port).aggregate(eq(TENANT), filter.capture(), eq("jour"), eq("montant"), eq(1001));
        assertThat(filter.getValue().dossierTypeCodes()).containsExactly("FAC");
        assertThat(filter.getValue().scope()).isEqualTo(scope);
    }

    @Test
    void theRestrictionAlsoAppliesToTheList() {
        when(port.search(eq(TENANT), any(), eq(0), eq(20)))
                .thenReturn(be.myrmacta.domain.dossier.model.DossierPage.empty(0, 20));
        DossierScope scope = new DossierScope(Set.of("OUVERT"), null);
        when(acl.findBySubject(TENANT, "u1")).thenReturn(List.of(grant("FAC")));
        for (AccessContext ctx : List.of(ADMIN, MEMBER)) {
            org.mockito.Mockito.clearInvocations(port);
            useCase.search(TENANT, SearchDossiersQuery.of(null, "FAC", null, 0, 20).within(scope), ctx);
            ArgumentCaptor<DossierSearchPort.Filter> filter = ArgumentCaptor.forClass(DossierSearchPort.Filter.class);
            verify(port).search(eq(TENANT), filter.capture(), eq(0), eq(20));
            assertThat(filter.getValue().scope()).isEqualTo(scope);
        }
    }

    @Test
    void withoutTheRightToReadTheTypeNothingIsSaidAboutIt() {
        when(acl.findBySubject(TENANT, "u1")).thenReturn(List.of(grant("AUTRE")));
        DossierFigures figures = useCase.aggregate(TENANT, query("FAC"), "secret", null, MEMBER);
        assertThat(figures.total()).isZero();
        assertThat(figures.groups()).isEmpty();
        verify(port, never()).aggregate(any(), any(), any(), any(), anyInt());
        verify(types, never()).findByCode(any(), any());
    }

    @Test
    void aReaderOfTheTypeAndTheUnrestrictedRolesGetTheFigure() {
        answers(group("", 1));
        when(acl.findBySubject(TENANT, "u1")).thenReturn(List.of(grant("FAC")));
        for (AccessContext ctx : List.of(MEMBER, ADMIN, AccessContext.user("w", Set.of("WORKFLOW_ADMIN")),
                AccessContext.user("s", Set.of("API_SERVICE")), AccessContext.system("test"))) {
            assertThat(useCase.aggregate(TENANT, query("FAC"), null, null, ctx).total()).isEqualByComparingTo("1");
        }
        assertThatThrownBy(() -> useCase.aggregate(TENANT, query("FAC"), null, null, AccessContext.service("c")))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> useCase.aggregate(TENANT, query("FAC"), null, null, AccessContext.external(UUID.randomUUID())))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void onlyNonSensitiveFieldsOfTheRightKindAreUsable() {
        answers();
        for (String groupBy : new String[] {"choix", "oui", "jour"}) {
            useCase.aggregate(TENANT, query("FAC"), groupBy, null, ADMIN);
        }
        for (String groupBy : new String[] {"texte", "montant", "secret", "absent"}) {
            assertThatThrownBy(() -> useCase.aggregate(TENANT, query("FAC"), groupBy, null, ADMIN))
                    .as(groupBy).isInstanceOf(InvalidDossierSearchException.class);
        }
        for (String sum : new String[] {"choix", "prime", "absent"}) {
            assertThatThrownBy(() -> useCase.aggregate(TENANT, query("FAC"), null, sum, ADMIN))
                    .as(sum).isInstanceOf(InvalidDossierSearchException.class);
        }
        assertThatThrownBy(() -> useCase.aggregate(TENANT, query(null), null, null, ADMIN))
                .isInstanceOf(InvalidDossierSearchException.class);
        assertThatThrownBy(() -> useCase.aggregate(TENANT, query("NOPE"), null, null, ADMIN))
                .isInstanceOf(InvalidDossierSearchException.class);
    }

    @Test
    void moreThanAThousandGroupsIsRefusedNotTruncated() {
        when(port.aggregate(eq(TENANT), any(), any(), any(), anyInt())).thenReturn(Collections.nCopies(1000, group("a", 1)));
        assertThat(useCase.aggregate(TENANT, query("FAC"), "jour", null, ADMIN).groups()).hasSize(1000);
        when(port.aggregate(eq(TENANT), any(), any(), any(), anyInt())).thenReturn(Collections.nCopies(1001, group("a", 1)));
        assertThatThrownBy(() -> useCase.aggregate(TENANT, query("FAC"), "jour", null, ADMIN))
                .isInstanceOf(InvalidDossierSearchException.class);
    }

    @Test
    void theRestrictionIsBounded() {
        Set<String> statuses = java.util.stream.IntStream.range(0, 20).mapToObj(Integer::toString)
                .collect(java.util.stream.Collectors.toSet());
        assertThat(new DossierScope(statuses, null).anyStatus()).hasSize(20);
        statuses.add("x");
        assertThatThrownBy(() -> new DossierScope(statuses, null)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new DossierScope(null, null).anyStatus()).isEmpty();
        assertThat(new DossierScope.Mine("u", Set.of()).userId()).isEqualTo("u");
        assertThatThrownBy(() -> new DossierScope.Mine(" ", Set.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DossierScope.Mine(null, Set.of())).isInstanceOf(IllegalArgumentException.class);
        assertThat(query("FAC").within(null).scope()).isEqualTo(DossierScope.NONE);
        assertThat(DossierFigures.empty().total()).isZero();
    }

    private static DossierTypeAclEntry grant(String type) {
        return new DossierTypeAclEntry(TENANT, type, "u1", DossierPermission.VIEW);
    }
}
