package be.myrmacta.domain.promotion.port.in;

/** Lecture des interfaces applicatives en place (§169), pour le portail applicatif. */
public interface UiAppQueryUseCase {

    /** Une interface de cet identifiant est-elle en place ? Un identifiant mal formé n'existe pas. */
    boolean exists(String appId);

    /**
     * Un fichier de l'interface en place, ou vide : identifiant ou chemin mal formé, interface ou fichier absent. Un chemin n'est jamais
     * interprété (pas de {@code ..}, pas de normalisation) : il doit être exactement celui d'un fichier de l'interface.
     */
    java.util.Optional<be.myrmacta.domain.promotion.model.UiAppFile> file(String appId, String path);
}
