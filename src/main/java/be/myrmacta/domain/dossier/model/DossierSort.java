package be.myrmacta.domain.dossier.model;

import java.util.Objects;

/**
 * §183 — le tri d'une liste de dossiers : {@code reference}, {@code createdAt}, {@code status} (celui affiché) ou
 * {@code fields.<nom>}. Sans tri, la recherche rend les dossiers par date de mise à jour, la plus récente d'abord.
 */
public record DossierSort(String by, boolean ascending) {

    private static final int MAX_CHARS = 200;

    public DossierSort {
        Objects.requireNonNull(by, "by");
        if (by.isBlank() || by.length() > MAX_CHARS) {
            throw new InvalidDossierSearchException("unsupported sort");
        }
    }

    /** {@code <clé>,asc|desc}. */
    public static DossierSort parse(String raw) {
        int comma = raw.lastIndexOf(',');
        String order = comma < 0 ? "" : raw.substring(comma + 1);
        if (!"asc".equals(order) && !"desc".equals(order)) {
            throw new InvalidDossierSearchException("a sort is written <key>,asc or <key>,desc");
        }
        return new DossierSort(raw.substring(0, comma), "asc".equals(order));
    }
}
