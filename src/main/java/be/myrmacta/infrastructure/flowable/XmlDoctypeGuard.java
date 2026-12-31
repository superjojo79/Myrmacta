package be.myrmacta.infrastructure.flowable;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;
import org.xml.sax.Attributes;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

/**
 * Refuse un document XML qui porte un DOCTYPE, avant de le confier à Flowable. La validation de schéma de Flowable 8.0.0
 * résout les DTD et entités externes (CVE-2026-142703, sans version corrigée) : un BPMN ou un DMN déposé ferait lire un fichier
 * local ou appeler une adresse interne. Aucun BPMN ni DMN n'a besoin d'un DOCTYPE.
 *
 * <p>Analyseur du JDK, celui de la validation de Flowable : même lecture de l'encodage. La lecture s'arrête à l'élément racine,
 * un DOCTYPE ne pouvant que le précéder.
 */
final class XmlDoctypeGuard {

    private static final String DISALLOW_DOCTYPE = "http://apache.org/xml/features/disallow-doctype-decl";

    private XmlDoctypeGuard() {}

    static void assertNoDoctype(byte[] xml) throws SAXException, IOException, ParserConfigurationException {
        SAXParserFactory factory = SAXParserFactory.newDefaultNSInstance();
        factory.setFeature(DISALLOW_DOCTYPE, true);
        try {
            factory.newSAXParser().parse(new ByteArrayInputStream(xml), new StopAtRoot());
        } catch (RootReached reached) {
            // no DOCTYPE before the root element
        }
    }

    private static final class StopAtRoot extends DefaultHandler {
        @Override
        public void startElement(String uri, String localName, String qName, Attributes attributes) throws SAXException {
            throw new RootReached();
        }
    }

    private static final class RootReached extends SAXException {
        private static final long serialVersionUID = 1L;
    }
}
