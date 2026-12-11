package be.myrmacta.domain.overlay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.overlay.model.OverlayLimits;
import org.junit.jupiter.api.Test;

/** TODO §163 (D-OVERLAY-LIMITS) — plafonds d'un appel : bornes à N (accepté) et N+1 (refusé). */
class OverlayLimitsTest {

    private static OverlayLimits of(int pages, long timeout, int in, int deposits, long depositBytes, int result) {
        return new OverlayLimits(pages, timeout, in, deposits, depositBytes, result);
    }

    @Test
    void acceptsEachBoundAtItsMaximumAndRefusesOneMore() {
        OverlayLimits max = OverlayLimits.HARD_MAXIMUM;
        assertThat(of(max.memoryPages(), max.timeoutMillis(), max.maxInputBytes(), max.maxDeposits(), max.maxDepositBytes(), max.maxResultBytes()))
                .isEqualTo(max);
        assertThatThrownBy(() -> of(max.memoryPages() + 1, max.timeoutMillis(), max.maxInputBytes(), max.maxDeposits(), max.maxDepositBytes(), max.maxResultBytes()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("memoryPages");
        assertThatThrownBy(() -> of(max.memoryPages(), max.timeoutMillis() + 1, max.maxInputBytes(), max.maxDeposits(), max.maxDepositBytes(), max.maxResultBytes()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("timeoutMillis");
        assertThatThrownBy(() -> of(max.memoryPages(), max.timeoutMillis(), max.maxInputBytes() + 1, max.maxDeposits(), max.maxDepositBytes(), max.maxResultBytes()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("maxInputBytes");
        assertThatThrownBy(() -> of(max.memoryPages(), max.timeoutMillis(), max.maxInputBytes(), max.maxDeposits() + 1, max.maxDepositBytes(), max.maxResultBytes()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("maxDeposits");
        assertThatThrownBy(() -> of(max.memoryPages(), max.timeoutMillis(), max.maxInputBytes(), max.maxDeposits(), max.maxDepositBytes() + 1, max.maxResultBytes()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("maxDepositBytes");
        assertThatThrownBy(() -> of(max.memoryPages(), max.timeoutMillis(), max.maxInputBytes(), max.maxDeposits(), max.maxDepositBytes(), max.maxResultBytes() + 1))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("maxResultBytes");
    }

    @Test
    void boundsTheTimeoutFloorAtNAndNMinusOne() {
        assertThat(of(1, OverlayLimits.MIN_TIMEOUT_MILLIS, 1, 1, 1, 1).timeoutMillis()).isEqualTo(50L);
        assertThatThrownBy(() -> of(1, OverlayLimits.MIN_TIMEOUT_MILLIS - 1, 1, 1, 1, 1))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("timeoutMillis");
    }

    @Test
    void refusesZeroAndNegativeValues() {
        assertThatThrownBy(() -> of(0, 1_000, 1, 1, 1, 1)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("memoryPages");
        assertThatThrownBy(() -> of(1, 0, 1, 1, 1, 1)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("timeoutMillis");
        assertThatThrownBy(() -> of(1, 1_000, -1, 1, 1, 1)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("maxInputBytes");
        assertThatThrownBy(() -> of(1, 1_000, 1, 0, 1, 1)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("maxDeposits");
        assertThatThrownBy(() -> of(1, 1_000, 1, 1, 0, 1)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("maxDepositBytes");
        assertThatThrownBy(() -> of(1, 1_000, 1, 1, 1, 0)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("maxResultBytes");
    }

    @Test
    void isWithinACeilingOnlyWhenEveryBoundIs() {
        OverlayLimits ceiling = of(1_024, 10_000, 1_000, 10, 1_000, 100);
        assertThat(of(1_024, 10_000, 1_000, 10, 1_000, 100).isWithin(ceiling)).isTrue();
        assertThat(of(1_025, 10_000, 1_000, 10, 1_000, 100).isWithin(ceiling)).isFalse();
        assertThat(of(1_024, 10_001, 1_000, 10, 1_000, 100).isWithin(ceiling)).isFalse();
        assertThat(of(1_024, 10_000, 1_001, 10, 1_000, 100).isWithin(ceiling)).isFalse();
        assertThat(of(1_024, 10_000, 1_000, 11, 1_000, 100).isWithin(ceiling)).isFalse();
        assertThat(of(1_024, 10_000, 1_000, 10, 1_001, 100).isWithin(ceiling)).isFalse();
        assertThat(of(1_024, 10_000, 1_000, 10, 1_000, 101).isWithin(ceiling)).isFalse();
    }

    @Test
    void defaultsAreWithinTheHardMaximum() {
        assertThat(OverlayLimits.DEFAULTS.isWithin(OverlayLimits.HARD_MAXIMUM)).isTrue();
    }
}
