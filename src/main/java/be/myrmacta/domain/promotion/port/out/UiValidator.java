package be.myrmacta.domain.promotion.port.out;

import java.util.List;
import java.util.Map;

/**
 * Contrôle d'une interface applicative avant son import. Échec fermé : tant qu'aucun validateur n'est fourni à l'exploitation,
 * l'interface n'est jamais importée.
 */
public interface UiValidator {

    Result validate(Map<String, String> files);

    /** Faux quand aucun validateur n'est en service : inutile alors de rassembler le contexte. */
    default boolean available() {
        return true;
    }

    /** @param available faux = aucun validateur en service ; @param errors diagnostics bloquants ; @param warnings avertissements */
    record Result(boolean available, List<String> errors, List<String> warnings) {

        public Result {
            errors = List.copyOf(errors);
            warnings = List.copyOf(warnings);
        }

        public static Result unavailable() {
            return new Result(false, List.of(), List.of());
        }

        public static Result valid(List<String> warnings) {
            return new Result(true, List.of(), warnings);
        }

        public static Result invalid(List<String> errors) {
            return new Result(true, errors, List.of());
        }

        public boolean isValid() {
            return available && errors.isEmpty();
        }
    }
}
