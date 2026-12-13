package be.myrmacta.domain.connector.port.out;

import be.myrmacta.domain.connector.contract.UiReads;
import java.util.Map;

/** Lit le marquage des lectures exposées dans la configuration d'une instance (clé {@code uiReads}). */
public interface UiReadsReader {

    /** @throws IllegalArgumentException marquage invalide */
    UiReads of(Map<String, Object> instanceConfig);
}
