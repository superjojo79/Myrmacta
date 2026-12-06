package be.myrmacta.domain.promotion.artifact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.promotion.port.out.GroupReferenceExtractor;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

class GroupReferenceCheckTest {

    private final GroupReferenceExtractor extractor = mock(GroupReferenceExtractor.class);
    private final GroupReferenceCheck check = new GroupReferenceCheck(extractor);
    private final byte[] xml = {1};

    @Test
    void rienDInconnuDonneUnTexteVide() {
        when(extractor.fromBpmn(xml)).thenReturn(Set.of("a", "b"));
        when(extractor.fromDmn(xml)).thenReturn(Set.of());
        assertThat(check.bpmnWarning(xml, Set.of("a", "b", "c"))).isEmpty();
        assertThat(check.dmnWarning(xml, Set.of())).isEmpty();
    }

    @Test
    void bpmnListeLesGroupesInconnusTries() {
        when(extractor.fromBpmn(xml)).thenReturn(Set.of("z", "a", "known"));
        assertThat(check.bpmnWarning(xml, Set.of("known"))).isEqualTo(
                "names user group(s) unknown here and absent from the bundle: [a, z]"
                        + " (their tasks stay unassigned, mail goes to the sorting queue).");
    }

    @Test
    void dmnListeLesGroupesInconnus() {
        when(extractor.fromDmn(xml)).thenReturn(Set.of("g"));
        assertThat(check.dmnWarning(xml, Set.of())).isEqualTo(
                "routes to user group(s) unknown here and absent from the bundle: [g]"
                        + " (such mail goes to the sorting queue).");
    }

    @Test
    void laListeEstPlafonneADixAvecLeResteCompte() {
        Set<String> many = new TreeSet<>();
        for (int i = 10; i < 22; i++) {
            many.add("g" + i);
        }
        when(extractor.fromBpmn(xml)).thenReturn(many);
        String w = check.bpmnWarning(xml, Set.of());
        assertThat(w).contains("[g10, g11, g12, g13, g14, g15, g16, g17, g18, g19] and 2 more");

        Set<String> ten = new TreeSet<>(many);
        ten.remove("g20");
        ten.remove("g21");
        when(extractor.fromDmn(xml)).thenReturn(ten);
        assertThat(check.dmnWarning(xml, Set.of())).contains("g19]").doesNotContain("more");
    }

    @Test
    void extracteurObligatoire() {
        assertThatThrownBy(() -> new GroupReferenceCheck(null)).hasMessage("extractor");
    }
}
