package be.myrmacta.domain.promotion.model;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * §163 (D-OVERLAY-REQUIRES) — un overlay dont dépend un bundle (flavor) : identifiant et intervalle de version.
 *
 * <p>Intervalle : un ou deux comparateurs séparés par une espace, chacun {@code >=}, {@code >}, {@code <=}, {@code <} ou {@code =}
 * suivi d'une version {@code X.Y.Z} (sans pré-version), par exemple {@code >=1.2.0 <2.0.0}. Un overlay installé en pré-version ne
 * satisfait jamais une exigence : une flavor ne dépend pas d'une version non publiée.
 */
public record OverlayRequirement(String id, String range) {

    /** Premier format de bundle qui porte des exigences : un format antérieur qui en déclare est refusé, jamais ignoré. */
    public static final int SINCE_FORMAT = 5;
    public static final int MAX_PER_BUNDLE = 20;
    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9-]{1,63}");
    private static final Pattern COMPARATOR = Pattern.compile("(>=|<=|>|<|=)((?:0|[1-9]\\d{0,8})\\.(?:0|[1-9]\\d{0,8})\\.(?:0|[1-9]\\d{0,8}))");
    private static final Pattern RELEASE = Pattern.compile("(0|[1-9]\\d*)\\.(0|[1-9]\\d*)\\.(0|[1-9]\\d*)");
    private static final int MAX_RANGE_CHARS = 64;

    public OverlayRequirement {
        if (id == null || !ID.matcher(id).matches()) {
            throw new InvalidBundleException("an overlay requirement needs an id matching [a-z][a-z0-9-]{1,63}");
        }
        if (range == null || range.length() > MAX_RANGE_CHARS || comparators(range).isEmpty()) {
            throw new InvalidBundleException("overlay requirement '" + id
                    + "': the version range must be one or two comparators such as '>=1.2.0 <2.0.0'");
        }
        if (!satisfiable(comparators(range))) {
            throw new InvalidBundleException("overlay requirement '" + id + "': the version range is contradictory (no version satisfies it)");
        }
    }

    /**
     * Existe-t-il une version {@code X.Y.Z} qui entre dans l'intervalle ? Le plus petit candidat est 0.0.0, une borne, ou le successeur
     * (patch + 1) d'une borne : on essaie ceux-là.
     */
    private static boolean satisfiable(List<String[]> comparators) {
        List<BigInteger[]> candidates = new ArrayList<>();
        candidates.add(new BigInteger[] {BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO});
        for (String[] c : comparators) {
            Matcher bound = RELEASE.matcher(c[1]);
            if (bound.matches()) {
                BigInteger[] b = parts(bound);
                candidates.add(b);
                candidates.add(new BigInteger[] {b[0], b[1], b[2].add(BigInteger.ONE)});
            }
        }
        return candidates.stream().anyMatch(v -> inside(v, comparators));
    }

    private static boolean inside(BigInteger[] version, List<String[]> comparators) {
        for (String[] c : comparators) {
            Matcher bound = RELEASE.matcher(c[1]);
            if (!bound.matches() || !holds(c[0], compare(version, parts(bound)))) {
                return false;
            }
        }
        return true;
    }

    /** Vrai si l'overlay installé en {@code version} entre dans l'intervalle (jamais pour une pré-version ou une version illisible). */
    public boolean accepts(String installedVersion) {
        Matcher m = installedVersion == null ? null : RELEASE.matcher(installedVersion);
        if (m == null || !m.matches()) {
            return false;
        }
        return inside(parts(m), comparators(range));
    }

    private static boolean holds(String op, int cmp) {
        return switch (op) {
            case ">=" -> cmp >= 0;
            case ">" -> cmp > 0;
            case "<=" -> cmp <= 0;
            case "<" -> cmp < 0;
            default -> cmp == 0;
        };
    }

    private static BigInteger[] parts(Matcher m) {
        return new BigInteger[] {new BigInteger(m.group(1)), new BigInteger(m.group(2)), new BigInteger(m.group(3))};
    }

    private static int compare(BigInteger[] a, BigInteger[] b) {
        for (int i = 0; i < 3; i++) {
            int c = a[i].compareTo(b[i]);
            if (c != 0) {
                return c;
            }
        }
        return 0;
    }

    /** Comparateurs de l'intervalle ({@code [opérateur, version]}), ou liste vide si l'intervalle n'est pas de la forme admise. */
    private static List<String[]> comparators(String range) {
        String[] tokens = range.split(" ", -1);
        if (tokens.length < 1 || tokens.length > 2) {
            return List.of();
        }
        List<String[]> result = new ArrayList<>();
        for (String token : tokens) {
            Matcher m = COMPARATOR.matcher(token);
            if (!m.matches()) {
                return List.of();
            }
            result.add(new String[] {m.group(1), m.group(2)});
        }
        return result;
    }

    @Override
    public String toString() {
        return id + " " + range;
    }
}
