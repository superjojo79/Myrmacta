package be.myrmacta.domain.promotion.model;

import java.util.List;

/**
 * §163 (D-OVERLAY-REQUIRES) — le bundle déclare des overlays que cette instance n'a pas (absents, révoqués ou non chargés) ou
 * dont la version est hors de l'intervalle : l'import est refusé en entier, rien n'est écrit. Le message ne nomme que les
 * identifiants et intervalles que le bundle a lui-même déclarés.
 */
public final class OverlayRequirementException extends RuntimeException {

    private final transient List<String> problems;

    public OverlayRequirementException(List<String> problems) {
        super("the bundle requires overlays this instance does not provide: " + String.join("; ", problems));
        this.problems = List.copyOf(problems);
    }

    public List<String> problems() {
        return problems;
    }
}
