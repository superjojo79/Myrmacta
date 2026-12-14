package be.myrmacta.domain.promotion.model;

/** Qui ouvre une interface : l'utilisateur connecté et s'il administre le tenant (il voit alors toutes les interfaces). */
public record UiAppViewer(String userId, boolean admin) {}
