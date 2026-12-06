package be.myrmacta.infrastructure.document;

import java.util.function.LongSupplier;
import org.thymeleaf.exceptions.TemplateProcessingException;

/**
 * Bornes de coût de l'évaluateur D-40 (registre §123, étendues aux templates de document par l'issue #43).
 * {@code null} laisse le comportement historique, sans budget.
 *
 * @param utilityMaxSize taille maximale (éléments ou caractères) de {@code #numbers.sequence} et {@code #strings.repeat} ;
 *     plafond des chiffres demandés à {@code #numbers.format*} ; {@code #strings.randomAlphanumeric} est refusé
 * @param stringMaxChars longueur maximale de toute chaîne produite par une évaluation ou passée à un utilitaire, et taille
 *     maximale de toute collection produite par un utilitaire
 * @param budget budget par rendu : chaque évaluation coûte 1, plus la longueur de l'expression et la taille des opérandes
 *     et du résultat (une chaîne pèse sa longueur divisée par 64)
 * @param timeoutMillis durée maximale d'un rendu, contrôlée à chaque évaluation et à chaque événement du gabarit
 */
public record ExpressionLimits(int utilityMaxSize, int stringMaxChars, long budget, long timeoutMillis) {

    static final String COST_MESSAGE = "Template cost limit exceeded";

    /**
     * Budget du rendu en cours sur ce fil. Il n'est pas une variable du contexte : un gabarit ne peut ni le lire ni le
     * masquer ({@code th:with}, {@code th:each}).
     */
    private static final ThreadLocal<Budget> CURRENT = new ThreadLocal<>();

    /** Ouvre un budget neuf pour un rendu ; à fermer (try-with-resources) à la fin du rendu. */
    public Scope begin() {
        return begin(System::nanoTime);
    }

    /**
     * Même budget, avec une horloge fournie à la place de {@link System#nanoTime()}. {@link #begin()} reste
     * l'horloge système : les tests placent ainsi l'échéance sans attendre le temps réel.
     */
    public Scope begin(LongSupplier nanoTime) {
        Budget previous = CURRENT.get();
        long now = nanoTime.getAsLong();
        CURRENT.set(new Budget(budget, now + timeoutMillis * 1_000_000L, stringMaxChars, nanoTime));
        return () -> {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        };
    }

    /** Échéance du rendu en cours, y compris entre deux évaluations (issue #43). */
    public static void checkDeadline() {
        Budget current = CURRENT.get();
        if (current != null && current.nanoTime.getAsLong() - current.deadlineNanos > 0) {
            throw new TemplateProcessingException(COST_MESSAGE + " (render time limit exceeded)");
        }
    }

    /**
     * Repart le compteur de concaténation. Appelé au début de chaque balise ou texte : les {@code +} imbriqués d'une
     * même expression s'additionnent, l'expression suivante non.
     */
    public static void resetMaterialized() {
        Budget current = CURRENT.get();
        if (current != null) {
            current.materializing = false;
            current.materializedChars = 0;
        }
    }

    /**
     * Compte une chaîne lue par le {@code +} de Thymeleaf ({@code toString} avant l'allocation). La première opérande
     * est déjà plafonnée à l'évaluation ; les suivantes font dépasser le plafond avant que la somme n'existe.
     */
    public static void accountMaterialized(int chars) {
        Budget current = CURRENT.get();
        if (current == null) {
            return;
        }
        if (!current.materializing) {
            current.materializing = true;
            current.materializedChars = chars;
            return;
        }
        long next = current.materializedChars + chars;
        if (next > current.stringMaxChars) {
            throw new TemplateProcessingException(
                    COST_MESSAGE + " (string longer than " + current.stringMaxChars + " characters)");
        }
        current.materializedChars = next;
        charge(Math.max(1L, chars / 64L));
    }

    /** Fin d'un rendu. */
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }

    /** Débite le budget du rendu en cours (sans effet hors d'un rendu) et contrôle l'échéance. */
    static void charge(long cost) {
        Budget current = CURRENT.get();
        if (current == null) {
            return;
        }
        current.remaining -= cost;
        if (current.remaining < 0) {
            throw new TemplateProcessingException(COST_MESSAGE + " (evaluation budget exhausted)");
        }
        if (current.nanoTime.getAsLong() - current.deadlineNanos > 0) {
            throw new TemplateProcessingException(COST_MESSAGE + " (render time limit exceeded)");
        }
    }

    private static final class Budget {
        private long remaining;
        private final long deadlineNanos;
        private final int stringMaxChars;
        private final LongSupplier nanoTime;
        private boolean materializing;
        private long materializedChars;

        Budget(long remaining, long deadlineNanos, int stringMaxChars, LongSupplier nanoTime) {
            this.remaining = remaining;
            this.deadlineNanos = deadlineNanos;
            this.stringMaxChars = stringMaxChars;
            this.nanoTime = nanoTime;
        }
    }
}
