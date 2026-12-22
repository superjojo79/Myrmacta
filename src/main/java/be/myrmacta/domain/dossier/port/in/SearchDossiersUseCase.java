package be.myrmacta.domain.dossier.port.in;

import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.DossierFigures;
import be.myrmacta.domain.dossier.model.DossierPage;
import be.myrmacta.domain.dossier.model.SearchDossiersQuery;

public interface SearchDossiersUseCase {
    DossierPage search(String tenantId, SearchDossiersQuery query, AccessContext ctx);

    /**
     * §178 — un chiffre sur les dossiers d'un type ({@code query.dossierTypeCode()} obligatoire ; page et taille sans effet), avec les
     * mêmes droits que la recherche : sans droit de lecture sur le type, un total nul. {@code groupBy} : champ SELECT, BOOLEAN ou DATE ;
     * {@code sumField} : champ NUMBER (absent : comptage). Jamais un champ sensible.
     */
    DossierFigures aggregate(String tenantId, SearchDossiersQuery query, String groupBy, String sumField, AccessContext ctx);
}
