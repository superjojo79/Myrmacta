package be.myrmacta.domain.promotion.port.out;

import java.util.Set;

/**
 * §163 (D-OVERLAY-REQUIRES) — identifiants d'overlay nommés littéralement (attribut {@code flowable:overlayId}) par un BPMN, pour
 * vérifier à l'import que le bundle les déclare dans {@code requires.overlays}. Un document illisible donne un ensemble vide : sa
 * validation, elle, le bloque ; l'exécution refuse de toute façon un overlay absent (NOT_LOADED).
 */
public interface OverlayReferenceExtractor {

    Set<String> fromBpmn(byte[] bpmnXml);
}
