package be.myrmacta.domain.promotion.port.in;

/** Lecture des interfaces applicatives en place (§169), pour le portail applicatif. */
public interface UiAppQueryUseCase {

    /** Une interface de cet identifiant est-elle en place ? Un identifiant mal formé n'existe pas. */
    boolean exists(String appId);
}
