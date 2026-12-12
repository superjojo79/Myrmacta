package be.myrmacta.infrastructure.promotion;

import be.myrmacta.domain.promotion.model.UiAppFiles;
import be.myrmacta.domain.promotion.port.out.UiValidator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Mémorise les résultats favorables, par empreinte de l'ensemble soumis : le plan puis l'application d'un même bundle ne coûtent qu'un
 * appel au validateur. Un refus, une indisponibilité ou un échec (saturation, délai) n'est jamais mémorisé : il peut être passager.
 * Borné, en mémoire seulement.
 */
public final class CachingUiValidator implements UiValidator {

    private final UiValidator delegate;
    private final Map<String, Result> cache;

    public CachingUiValidator(UiValidator delegate, int capacity) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        this.cache = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Result> eldest) {
                return size() > capacity;
            }
        };
    }

    @Override
    public boolean available() {
        return delegate.available();
    }

    @Override
    public Result validate(Map<String, String> files) {
        String key = UiAppFiles.fingerprint(files);
        synchronized (cache) {
            Result known = cache.get(key);
            if (known != null) {
                return known;
            }
        }
        Result result = delegate.validate(files);
        if (result.isValid()) {
            synchronized (cache) {
                cache.put(key, result);
            }
        }
        return result;
    }
}
