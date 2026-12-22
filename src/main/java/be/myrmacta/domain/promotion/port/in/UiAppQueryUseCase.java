package be.myrmacta.domain.promotion.port.in;

/** Lecture des interfaces applicatives en place (§169), pour le portail applicatif. */
public interface UiAppQueryUseCase {

    /**
     * Cet utilisateur peut-il ouvrir l'interface ? Il faut qu'elle soit en place et qu'il administre le tenant ou soit membre d'un
     * groupe autorisé (aucun groupe autorisé : personne d'autre). Un identifiant mal formé n'existe pas. Le contrôle d'accès passe avant
     * toute lecture de l'interface : « refusé » et « inconnu » suivent le même chemin et se confondent pour l'appelant.
     */
    boolean exists(String appId, be.myrmacta.domain.promotion.model.UiAppViewer viewer);

    /**
     * Un fichier de l'interface en place, ou vide : identifiant ou chemin mal formé, interface ou fichier absent. Un chemin n'est jamais
     * interprété (pas de {@code ..}, pas de normalisation) : il doit être exactement celui d'un fichier de l'interface.
     */
    java.util.Optional<be.myrmacta.domain.promotion.model.UiAppFile> file(String appId, String path, be.myrmacta.domain.promotion.model.UiAppViewer viewer);

    /** Les chemins des fichiers de l'interface en place, triés, ou vide (mêmes cas que {@link #file}) : le renderer ne peut pas deviner ses écrans. */
    java.util.Optional<java.util.List<String>> paths(String appId, be.myrmacta.domain.promotion.model.UiAppViewer viewer);
}
