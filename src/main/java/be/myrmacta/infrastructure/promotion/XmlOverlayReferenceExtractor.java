package be.myrmacta.infrastructure.promotion;

import be.myrmacta.domain.promotion.port.out.OverlayReferenceExtractor;
import java.io.ByteArrayInputStream;
import java.util.Set;
import java.util.TreeSet;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/** §163 (D-OVERLAY-REQUIRES) — lecture StAX (sans DTD ni entité externe) : valeur de {@code flowable:overlayId} de tout élément. */
public final class XmlOverlayReferenceExtractor implements OverlayReferenceExtractor {

    @Override
    public Set<String> fromBpmn(byte[] bpmnXml) {
        Set<String> ids = new TreeSet<>();
        try {
            XMLInputFactory factory = XMLInputFactory.newFactory();
            factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
            factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
            factory.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, true);
            XMLStreamReader reader = factory.createXMLStreamReader(new ByteArrayInputStream(bpmnXml));
            while (reader.hasNext()) {
                if (reader.next() == XMLStreamConstants.START_ELEMENT) {
                    String id = reader.getAttributeValue(XmlGroupReferenceExtractor.FLOWABLE_NS, "overlayId");
                    if (id != null) {
                        ids.add(id.strip());
                    }
                }
            }
        } catch (XMLStreamException | RuntimeException e) {
            return Set.of();
        }
        return ids;
    }
}
