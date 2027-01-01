import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Génère la table des points de code refusés par {@code OverlayNames.isSafeDepositName}.
 *
 * <p>La parité est celle du JDK qui exécute ce générateur, pas celle d'une version Unicode
 * éventuellement différente d'une crate Rust. Les substituts figurent dans la table pour
 * documenter l'union des catégories, même s'ils ne sont pas encodables en UTF-8.
 *
 * <p>Usage : {@code java gen_unicode_ranges.java src/unicode_ranges.rs}
 */
public class gen_unicode_ranges {
    private record Range(int from, int to) {}

    private static boolean refused(int cp) {
        int type = Character.getType(cp);
        return Character.isISOControl(cp)
                || type == Character.FORMAT
                || type == Character.LINE_SEPARATOR
                || type == Character.PARAGRAPH_SEPARATOR
                || type == Character.UNASSIGNED
                || type == Character.SURROGATE
                || type == Character.PRIVATE_USE;
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            throw new IllegalArgumentException("usage: java gen_unicode_ranges.java <fichier.rs>");
        }
        List<Range> ranges = new ArrayList<>();
        int start = -1;
        for (int cp = 0; cp <= Character.MAX_CODE_POINT; cp++) {
            if (refused(cp)) {
                if (start < 0) {
                    start = cp;
                }
            } else if (start >= 0) {
                ranges.add(new Range(start, cp - 1));
                start = -1;
            }
        }
        if (start >= 0) {
            ranges.add(new Range(start, Character.MAX_CODE_POINT));
        }
        StringBuilder rust = new StringBuilder();
        rust.append("// Généré par gen_unicode_ranges.java avec le JDK ")
                .append(Runtime.version())
                .append(". Ne pas éditer à la main.\n");
        rust.append("// Union Cc, Cf, Zl, Zp, Cn, Cs et Co, alignée sur OverlayNames.isSafeDepositName.\n");
        rust.append("static REFUSED_UNICODE_RANGES: &[(u32, u32)] = &[\n");
        for (Range range : ranges) {
            rust.append(String.format(Locale.ROOT, "    (0x%04X, 0x%04X),%n", range.from(), range.to()));
        }
        rust.append("];\n");
        Files.writeString(Path.of(args[0]), rust.toString());
        System.out.println(ranges.size() + " plages écrites dans " + args[0] + " (JDK " + Runtime.version() + ")");
    }
}