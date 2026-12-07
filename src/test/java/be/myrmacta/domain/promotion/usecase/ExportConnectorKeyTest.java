package be.myrmacta.domain.promotion.usecase;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.AbstractSet;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Clé de fichier d'un connecteur exporté : stable et unique, sans jamais boucler (issue #189). */
class ExportConnectorKeyTest {

    /** Un ensemble qui échoue franchement au lieu de laisser une boucle tourner : un mutant qui nie le test d'unicité. */
    private static final class BudgetSet extends AbstractSet<String> {
        private final Set<String> inner = new HashSet<>();
        private int adds;

        @Override
        public boolean add(String value) {
            if (++adds > 20) {
                throw new AssertionError("connectorKey ne termine pas : plus de 20 essais");
            }
            return inner.add(value);
        }

        @Override
        public Iterator<String> iterator() {
            return inner.iterator();
        }

        @Override
        public int size() {
            return inner.size();
        }
    }

    @Test
    void slugifiesTheNameAndAddsItToTheUsedSet() {
        Set<String> used = new BudgetSet();
        assertThat(ExportConfigurationUseCaseImpl.connectorKey("Mon Connecteur HTTP!", used)).isEqualTo("mon-connecteur-http");
        assertThat(used).containsExactly("mon-connecteur-http");
    }

    @Test
    void collidingNamesGetIncreasingSuffixes() {
        Set<String> used = new BudgetSet();
        assertThat(ExportConfigurationUseCaseImpl.connectorKey("Acme", used)).isEqualTo("acme");
        assertThat(ExportConfigurationUseCaseImpl.connectorKey("ACME", used)).isEqualTo("acme-2");
        assertThat(ExportConfigurationUseCaseImpl.connectorKey("acme!", used)).isEqualTo("acme-3");
        assertThat(used).containsExactlyInAnyOrder("acme", "acme-2", "acme-3");
    }

    @Test
    void anEmptySlugFallsBackAndALongOneIsCut() {
        assertThat(ExportConfigurationUseCaseImpl.connectorKey("???", new BudgetSet())).isEqualTo("connector");
        assertThat(ExportConfigurationUseCaseImpl.connectorKey("x".repeat(150), new BudgetSet())).hasSize(100);
    }
}
