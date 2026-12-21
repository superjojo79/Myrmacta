package be.myrmacta.domain.overlay;

import static org.assertj.core.api.Assertions.assertThat;

import be.myrmacta.domain.overlay.model.DepositNameSet;
import org.junit.jupiter.api.Test;

/** TODO §163 (D-OVERLAY-HOST-API) — un nom de dépôt ne peut être ni un doublon, ni le préfixe d'un autre (fichier et dossier). */
class DepositNameSetTest {

    @Test
    void acceptsDistinctNamesAndSiblingsUnderTheSameFolder() {
        DepositNameSet names = new DepositNameSet();
        assertThat(names.add("out/a.txt")).isTrue();
        assertThat(names.add("out/b.txt")).isTrue();
        assertThat(names.add("out/sub/c.txt")).isTrue();
        assertThat(names.add("other")).isTrue();
    }

    @Test
    void refusesAnExactDuplicateAndOneThatDiffersByCaseOrNormalization() {
        DepositNameSet names = new DepositNameSet();
        assertThat(names.add("out/A.txt")).isTrue();
        assertThat(names.add("out/A.txt")).isFalse();
        assertThat(names.add("out/a.txt")).isFalse();
        assertThat(names.add("é.txt")).isTrue();
        assertThat(names.add("e\u0301.txt")).isFalse();
    }

    @Test
    void refusesAFileBelowAnExistingFile() {
        DepositNameSet names = new DepositNameSet();
        assertThat(names.add("out/a")).isTrue();
        assertThat(names.add("out/a/b")).isFalse();
        assertThat(names.add("out/A/b/c")).isFalse();
    }

    @Test
    void refusesAFileThatTakesTheNameOfAnExistingFolder() {
        DepositNameSet names = new DepositNameSet();
        assertThat(names.add("out/a/b")).isTrue();
        assertThat(names.add("out/a")).isFalse();
        assertThat(names.add("OUT")).isFalse();
    }

    @Test
    void aSharedTextPrefixThatIsNotAWholeSegmentIsNotACollision() {
        DepositNameSet names = new DepositNameSet();
        assertThat(names.add("out/a")).isTrue();
        assertThat(names.add("out/ab")).isTrue();
        assertThat(names.add("out/a.b/c")).isTrue();
        assertThat(names.add("o")).isTrue();
    }

    @Test
    void aRefusedNameLeavesNoTraceSoALaterValidNameStillPasses() {
        DepositNameSet names = new DepositNameSet();
        assertThat(names.add("x/y")).isTrue();
        assertThat(names.add("x/y/z/w")).isFalse();
        assertThat(names.add("x/z/w")).isTrue();
    }
}
