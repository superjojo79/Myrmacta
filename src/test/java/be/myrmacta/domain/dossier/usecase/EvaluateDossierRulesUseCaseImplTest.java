package be.myrmacta.domain.dossier.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.dossier.DossierAccessPolicy;
import be.myrmacta.domain.dossier.DossierFieldRules;
import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.DossierNotFoundException;
import be.myrmacta.domain.dossier.model.DossierType;
import be.myrmacta.domain.dossier.model.FieldDefinition;
import be.myrmacta.domain.dossier.model.FieldType;
import be.myrmacta.domain.dossier.model.FieldValidationError;
import be.myrmacta.domain.dossier.port.in.EvaluateDossierRulesUseCase.Result;
import be.myrmacta.domain.dossier.port.out.DossierTypeRepository;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class EvaluateDossierRulesUseCaseImplTest {

    private final DossierTypeRepository types = mock(DossierTypeRepository.class);
    private final DossierAccessPolicy policy = mock(DossierAccessPolicy.class);
    private final DossierFieldRules rules = mock(DossierFieldRules.class);
    private final AccessContext ctx = AccessContext.user("alice", Set.of("TENANT_ADMIN"));
    private EvaluateDossierRulesUseCaseImpl useCase;

    @BeforeEach
    void setUp() {
        useCase = new EvaluateDossierRulesUseCaseImpl(types, policy, rules);
    }

    private static FieldDefinition plain(String name, boolean sensitive) {
        return new FieldDefinition(name, name, FieldType.STRING, false, null, null, null, sensitive, null, null, null);
    }

    private static FieldDefinition computed(String name, String formula) {
        return new FieldDefinition(name, name, FieldType.NUMBER, false, null, null, null, false, null, null, null,
                formula, null, null);
    }

    private DossierType type(List<FieldDefinition> defs) {
        return new DossierType(UUID.randomUUID(), "t1", "DT", "Dossier", "wf", true, false, defs, null, false, null,
                List.of(), "u", "u");
    }

    @Test
    void sansRegleRetourneUnResultatVideSansAppelerLeMoteur() {
        when(types.findByCode("t1", "DT")).thenReturn(Optional.of(type(List.of(plain("a", false)))));

        Result r = useCase.evaluate("t1", "DT", Map.of("a", "x"), ctx);

        assertThat(r.computed()).isEmpty();
        assertThat(r.hidden()).isEmpty();
        assertThat(r.requiredByRule()).isEmpty();
        assertThat(r.errors()).isEmpty();
        verify(policy).assertCanEditType("t1", "DT", ctx);
        verify(rules, never()).apply(any(), any(), anySet());
    }

    @Test
    void typeInconnuLeveNotFound() {
        when(types.findByCode("t1", "DT")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.evaluate("t1", "DT", Map.of(), ctx))
                .isInstanceOf(DossierNotFoundException.class)
                .hasMessage("Dossier type not found: t1/DT");
    }

    @Test
    void parametresNulsRefuses() {
        assertThatThrownBy(() -> useCase.evaluate(null, "DT", Map.of(), ctx))
                .isInstanceOf(NullPointerException.class).hasMessage("tenantId");
        assertThatThrownBy(() -> useCase.evaluate("t1", null, Map.of(), ctx))
                .isInstanceOf(NullPointerException.class).hasMessage("dossierTypeCode");
        assertThatThrownBy(() -> useCase.evaluate("t1", "DT", Map.of(), null))
                .isInstanceOf(NullPointerException.class).hasMessage("ctx");
    }

    @Test
    void constructeurRefuseLesDependancesNulles() {
        assertThatThrownBy(() -> new EvaluateDossierRulesUseCaseImpl(null, policy, rules))
                .isInstanceOf(NullPointerException.class).hasMessage("typeRepository");
        assertThatThrownBy(() -> new EvaluateDossierRulesUseCaseImpl(types, null, rules))
                .isInstanceOf(NullPointerException.class).hasMessage("accessPolicy");
        assertThatThrownBy(() -> new EvaluateDossierRulesUseCaseImpl(types, policy, null))
                .isInstanceOf(NullPointerException.class).hasMessage("fieldRules");
    }

    @Test
    void ecarteLesChampsSensiblesEtNulsAvantLesRegles() {
        List<FieldDefinition> defs = List.of(plain("secret", true), plain("open", false), plain("nul", false),
                computed("total", "a + b"));
        when(types.findByCode("t1", "DT")).thenReturn(Optional.of(type(defs)));
        when(rules.apply(any(), any(), anySet())).thenReturn(new DossierFieldRules.Outcome(
                Map.of("total", 5, "open", "x"), defs, List.of(), Set.of(), Set.of()));

        Map<String, Object> input = new HashMap<>();
        input.put("secret", "s3");
        input.put("open", "x");
        input.put("nul", null);
        input.put("inconnu", "y");
        useCase.evaluate("t1", "DT", input, ctx);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(rules).apply(eq(defs), captor.capture(), eq(Set.of()));
        assertThat(captor.getValue()).containsOnlyKeys("open", "inconnu");
    }

    @Test
    void champsNulsAcceptes() {
        List<FieldDefinition> defs = List.of(computed("total", "1"));
        when(types.findByCode("t1", "DT")).thenReturn(Optional.of(type(defs)));
        when(rules.apply(any(), any(), anySet())).thenReturn(
                new DossierFieldRules.Outcome(Map.of("total", 1), defs, List.of(), Set.of(), Set.of()));

        assertThat(useCase.evaluate("t1", "DT", null, ctx).computed()).containsEntry("total", 1);
    }

    @Test
    void neRetourneQueLesChampsCalculesEtRecopieMasquesObligatoiresEtErreurs() {
        List<FieldDefinition> defs = List.of(plain("open", false), computed("total", "1"), computed("absent", "2"));
        when(types.findByCode("t1", "DT")).thenReturn(Optional.of(type(defs)));
        when(rules.apply(any(), any(), anySet())).thenReturn(new DossierFieldRules.Outcome(
                Map.of("open", "x", "total", 7), defs,
                List.of(new FieldValidationError("open", "CODE", "bad", null)),
                Set.of("h"), Set.of("r")));

        Result r = useCase.evaluate("t1", "DT", Map.of("open", "x"), ctx);

        assertThat(r.computed()).containsOnlyKeys("total").containsEntry("total", 7);
        assertThat(r.hidden()).containsExactly("h");
        assertThat(r.requiredByRule()).containsExactly("r");
        assertThat(r.errors()).hasSize(1);
        assertThat(r.errors().get(0).field()).isEqualTo("open");
        assertThat(r.errors().get(0).message()).isEqualTo("bad");
    }
}
