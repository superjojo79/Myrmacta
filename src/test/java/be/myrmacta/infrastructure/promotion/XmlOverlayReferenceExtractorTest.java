package be.myrmacta.infrastructure.promotion;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** §163 (D-OVERLAY-REQUIRES) — les overlays nommés par un BPMN, lus sans DTD ni entité externe. */
class XmlOverlayReferenceExtractorTest {

    private final XmlOverlayReferenceExtractor extractor = new XmlOverlayReferenceExtractor();

    private static byte[] xml(String body) {
        return ("<definitions xmlns=\"http://www.omg.org/spec/BPMN/20100524/MODEL\" xmlns:flowable=\"http://flowable.org/bpmn\">"
                + "<process id=\"p\">" + body + "</process></definitions>").getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void collectsEveryLiteralOverlayId() {
        assertThat(extractor.fromBpmn(xml("<serviceTask id=\"a\" flowable:overlayId=\"zip-reader\"/>"
                + "<serviceTask id=\"b\" flowable:overlayId=\" ocr \"/><serviceTask id=\"c\"/>"))).containsExactly("ocr", "zip-reader");
    }

    @Test
    void noOverlayCallGivesAnEmptySet() {
        assertThat(extractor.fromBpmn(xml("<serviceTask id=\"a\"/>"))).isEmpty();
    }

    @Test
    void aSameNamedAttributeInAnotherNamespaceIsNotAnOverlayCall() {
        assertThat(extractor.fromBpmn(xml("<serviceTask id=\"a\" overlayId=\"x\"/>"))).isEmpty();
    }

    @Test
    void unreadableOrHostileDocumentsGiveAnEmptySetWithoutResolvingAnything() {
        assertThat(extractor.fromBpmn("not xml".getBytes(StandardCharsets.UTF_8))).isEmpty();
        assertThat(extractor.fromBpmn(new byte[0])).isEmpty();
        byte[] doctype = ("<?xml version=\"1.0\"?><!DOCTYPE d [<!ENTITY x SYSTEM \"file:///etc/passwd\">]>"
                + "<definitions xmlns:flowable=\"http://flowable.org/bpmn\"><a flowable:overlayId=\"&x;\"/></definitions>")
                .getBytes(StandardCharsets.UTF_8);
        assertThat(extractor.fromBpmn(doctype)).isEmpty();
    }
}
