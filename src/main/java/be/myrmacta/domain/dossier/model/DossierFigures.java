package be.myrmacta.domain.dossier.model;

import java.math.BigDecimal;
import java.util.List;

/** Un chiffre sur les dossiers d'un type (§178) : le total, et ses groupes quand un regroupement est demandé. */
public record DossierFigures(BigDecimal total, List<Group> groups) {

    /** @param key la valeur du champ de regroupement ; {@code ""} : sans valeur */
    public record Group(String key, BigDecimal value) {}

    public DossierFigures {
        groups = List.copyOf(groups);
    }

    public static DossierFigures empty() {
        return new DossierFigures(BigDecimal.ZERO, List.of());
    }
}
