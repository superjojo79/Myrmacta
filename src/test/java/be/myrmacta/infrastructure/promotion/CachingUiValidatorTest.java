package be.myrmacta.infrastructure.promotion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.promotion.port.out.UiValidator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Cache des résultats favorables du validateur d'interface. */
class CachingUiValidatorTest {

    private final AtomicInteger calls = new AtomicInteger();

    private UiValidator counting(UiValidator.Result result) {
        return f -> {
            calls.incrementAndGet();
            return result;
        };
    }

    @Test
    void aValidResultIsComputedOncePerInput() {
        var cached = new CachingUiValidator(counting(UiValidator.Result.valid(List.of("w"))), 4);
        Map<String, String> a = Map.of("ui/app.yaml", "1");
        assertThat(cached.validate(a).warnings()).containsExactly("w");
        assertThat(cached.validate(Map.of("ui/app.yaml", "1")).warnings()).containsExactly("w");
        assertThat(calls).hasValue(1);
        cached.validate(Map.of("ui/app.yaml", "2"));
        assertThat(calls).hasValue(2);
    }

    @Test
    void refusalsAndUnavailabilityAreNeverRemembered() {
        for (UiValidator.Result result : List.of(UiValidator.Result.invalid(List.of("e")), UiValidator.Result.unavailable())) {
            calls.set(0);
            var cached = new CachingUiValidator(counting(result), 4);
            cached.validate(Map.of("a", "1"));
            cached.validate(Map.of("a", "1"));
            assertThat(calls).hasValue(2);
        }
    }

    @Test
    void theCacheIsBoundedAndEvictsTheLeastRecentlyUsed() {
        var cached = new CachingUiValidator(counting(UiValidator.Result.valid(List.of())), 2);
        cached.validate(Map.of("a", "1"));
        cached.validate(Map.of("a", "2"));
        cached.validate(Map.of("a", "1")); // 1 redevient le plus récent
        cached.validate(Map.of("a", "3")); // évince 2
        assertThat(calls).hasValue(3);
        cached.validate(Map.of("a", "1"));
        assertThat(calls).hasValue(3);
        cached.validate(Map.of("a", "2"));
        assertThat(calls).hasValue(4);
    }

    @Test
    void aNonPositiveCapacityIsRefused() {
        assertThatThrownBy(() -> new CachingUiValidator(f -> UiValidator.Result.unavailable(), 0)).isInstanceOf(IllegalArgumentException.class);
    }
}
