package be.myrmacta.domain.promotion.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** §163 (D-OVERLAY-REQUIRES) — exigence d'overlay : forme de l'intervalle, bornes, format du bundle, empreinte. */
class OverlayRequirementTest {

    private static final Instant T = Instant.parse("2026-12-21T10:00:00Z");

    @Test
    void aRangeAcceptsTheVersionsInsideItAndNoOther() {
        OverlayRequirement r = new OverlayRequirement("zip-reader", ">=1.2.0 <2.0.0");
        assertThat(r.accepts("1.2.0")).isTrue();
        assertThat(r.accepts("1.99.7")).isTrue();
        assertThat(r.accepts("1.1.9")).isFalse();
        assertThat(r.accepts("2.0.0")).isFalse();
        assertThat(r.accepts("10.0.0")).isFalse();
    }

    @Test
    void everyComparatorHasItsOwnMeaningAtTheBoundary() {
        assertThat(new OverlayRequirement("ab", ">1.0.0").accepts("1.0.0")).isFalse();
        assertThat(new OverlayRequirement("ab", ">1.0.0").accepts("1.0.1")).isTrue();
        assertThat(new OverlayRequirement("ab", "<=1.0.0").accepts("1.0.0")).isTrue();
        assertThat(new OverlayRequirement("ab", "<=1.0.0").accepts("1.0.1")).isFalse();
        assertThat(new OverlayRequirement("ab", "<1.0.0").accepts("1.0.0")).isFalse();
        assertThat(new OverlayRequirement("ab", "=1.0.0").accepts("1.0.0")).isTrue();
        assertThat(new OverlayRequirement("ab", "=1.0.0").accepts("1.0.1")).isFalse();
    }

    @Test
    void numbersAreComparedAsNumbersNotAsText() {
        assertThat(new OverlayRequirement("ab", ">=1.9.0").accepts("1.10.0")).isTrue();
        assertThat(new OverlayRequirement("ab", "<1.10.0").accepts("1.9.9")).isTrue();
    }

    @Test
    void aPreReleaseOrUnreadableVersionNeverSatisfiesARequirement() {
        OverlayRequirement r = new OverlayRequirement("ab", ">=1.0.0");
        assertThat(r.accepts("2.0.0-rc.1")).isFalse();
        assertThat(r.accepts("not-a-version")).isFalse();
        assertThat(r.accepts("")).isFalse();
        assertThat(r.accepts(null)).isFalse();
        assertThat(r.accepts("99999999999999999999.0.0")).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "1.0.0", ">=1.0", ">=1.0.0-rc", ">=1.0.0 <2.0.0 <3.0.0", ">=1.0.0  <2.0.0", " >=1.0.0", ">=1.0.0 ",
            "^1.0.0", "~1.0.0", ">= 1.0.0", ">=01.0.0", ">=1.0.0 || <0.5.0", "*", ">=1.0.0\n<2.0.0", ">=1234567890.0.0"})
    void aMalformedRangeIsRefused(String range) {
        assertThatThrownBy(() -> new OverlayRequirement("ab", range)).isInstanceOf(InvalidBundleException.class);
    }

    @Test
    void aRangeAtTheMaximumLengthIsAcceptedOneBeyondIsRefusedByTheForm() {
        assertThat(new OverlayRequirement("ab", ">=123456789.123456789.123456788 <123456789.123456789.123456789")).isNotNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "a", "A1", "1ab", "a_b", "a b", "../x", "a/b"})
    void anInvalidIdIsRefused(String id) {
        assertThatThrownBy(() -> new OverlayRequirement(id, ">=1.0.0")).isInstanceOf(InvalidBundleException.class);
    }

    @Test
    void aNullIdOrRangeIsRefused() {
        assertThatThrownBy(() -> new OverlayRequirement(null, ">=1.0.0")).isInstanceOf(InvalidBundleException.class);
        assertThatThrownBy(() -> new OverlayRequirement("ab", null)).isInstanceOf(InvalidBundleException.class);
    }

    @Test
    void anIdOfSixtyFourCharactersIsAcceptedAndSixtyFiveIsRefused() {
        assertThat(new OverlayRequirement("a" + "b".repeat(63), ">=1.0.0")).isNotNull();
        assertThatThrownBy(() -> new OverlayRequirement("a" + "b".repeat(64), ">=1.0.0")).isInstanceOf(InvalidBundleException.class);
    }

    @Test
    void requirementsNeedFormatFiveAndAreBounded() {
        List<OverlayRequirement> one = List.of(new OverlayRequirement("ab", ">=1.0.0"));
        assertThat(new ConfigurationBundle(5, T, "", "", List.of(), one).requiredOverlays()).isEqualTo(one);
        assertThatThrownBy(() -> new ConfigurationBundle(4, T, "", "", List.of(), one))
                .isInstanceOf(InvalidBundleException.class).hasMessageContaining("formatVersion 4");
        assertThatThrownBy(() -> new ConfigurationBundle(6, T, "", "", List.of())).isInstanceOf(InvalidBundleException.class);

        List<OverlayRequirement> max = new ArrayList<>();
        for (int i = 0; i < OverlayRequirement.MAX_PER_BUNDLE; i++) {
            max.add(new OverlayRequirement("ov" + i, ">=1.0.0"));
        }
        assertThat(new ConfigurationBundle(5, T, "", "", List.of(), max).requiredOverlays()).hasSize(OverlayRequirement.MAX_PER_BUNDLE);
        max.add(new OverlayRequirement("ovx", ">=1.0.0"));
        assertThatThrownBy(() -> new ConfigurationBundle(5, T, "", "", List.of(), max)).isInstanceOf(InvalidBundleException.class);
    }

    @Test
    void anOverlayRequiredTwiceIsRefused() {
        List<OverlayRequirement> twice = List.of(new OverlayRequirement("ab", ">=1.0.0"), new OverlayRequirement("ab", "<2.0.0"));
        assertThatThrownBy(() -> new ConfigurationBundle(5, T, "", "", List.of(), twice))
                .isInstanceOf(InvalidBundleException.class).hasMessageContaining("twice");
    }

    @Test
    void requirementsAreCoveredByTheFingerprintAndAnEmptyListChangesNothing() {
        ConfigurationBundle none = new ConfigurationBundle(5, T, "", "", List.of());
        ConfigurationBundle a = new ConfigurationBundle(5, T, "", "", List.of(), List.of(new OverlayRequirement("ab", ">=1.0.0")));
        ConfigurationBundle b = new ConfigurationBundle(5, T, "", "", List.of(), List.of(new OverlayRequirement("ab", ">=1.0.1")));
        ConfigurationBundle c = new ConfigurationBundle(5, T, "", "", List.of(), List.of(new OverlayRequirement("cd", ">=1.0.0")));
        assertThat(a.sha256()).isNotEqualTo(none.sha256()).isNotEqualTo(b.sha256()).isNotEqualTo(c.sha256());
        // empreinte d'un bundle sans entrée ni exigence : celle de la chaîne vide, inchangée depuis le format 3
        assertThat(none.sha256()).isEqualTo(BundleEntry.sha256(new byte[0]));
    }

    @ParameterizedTest
    @ValueSource(strings = {">=2.0.0 <1.0.0", ">=1.0.0 <1.0.0", ">1.0.0 <1.0.1", ">1.0.0 <=1.0.0", "=1.0.0 =2.0.0", "=1.0.0 >1.0.0", "<0.0.0",
            "=1.0.0 <1.0.0", ">=1.0.1 <=1.0.0"})
    void aContradictoryRangeIsRefused(String range) {
        assertThatThrownBy(() -> new OverlayRequirement("ab", range)).isInstanceOf(InvalidBundleException.class)
                .hasMessageContaining("contradictory");
    }

    @ParameterizedTest
    @ValueSource(strings = {">=1.0.0 <=1.0.0", ">=1.0.0 <1.0.1", ">1.0.0 <1.0.2", "=1.0.0 >=1.0.0", "<=0.0.0", ">=0.0.0", "<0.0.1", ">=1.0.0 >=2.0.0"})
    void aRangeWithExactlyOneOrMoreVersionIsAccepted(String range) {
        assertThat(new OverlayRequirement("ab", range)).isNotNull();
    }
}
