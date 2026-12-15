package be.myrmacta.domain.promotion.model;

import java.util.Set;

/** Une interface en place et les groupes autorisés à l'ouvrir (vide : personne, hors administrateurs). */
public record UiAppAccess(String appId, int version, Set<String> groups) {}
