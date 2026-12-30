package be.myrmacta.infrastructure.flowable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.workflow.model.InvalidBpmnException;
import be.myrmacta.domain.workflow.model.InvalidDmnException;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** CVE-2026-142703 : un BPMN ou un DMN portant un DOCTYPE est refusé avant que Flowable ne le lise. */
class FlowableParserDoctypeTest {

    private final FlowableBpmnParserAdapter bpmn = new FlowableBpmnParserAdapter();
    private final FlowableDmnParserAdapter dmn = new FlowableDmnParserAdapter();
    private final AtomicInteger requests = new AtomicInteger();
    private HttpServer server;

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void bpmnExternalDtd_isRefusedWithoutAnyRequest() {
        assertBpmnRefused(() -> bpmn.extractProcessDefinitionKey(bpmn(externalDtd(), "", StandardCharsets.UTF_8)));
    }

    @Test
    void bpmnExternalEntity_isRefusedWithoutAnyRequest() {
        assertBpmnRefused(() -> bpmn.extractProcessDefinitionKey(bpmn(externalEntity(), "&x;", StandardCharsets.UTF_8)));
    }

    @Test
    void bpmnInUtf16_isRefusedWithoutAnyRequest() {
        assertBpmnRefused(() -> bpmn.extractProcessDefinitionKey(bpmn(externalDtd(), "", StandardCharsets.UTF_16)));
    }

    @Test
    void everyOtherBpmnReading_isRefusedWithoutAnyRequest() {
        byte[] xml = bpmn(externalDtd(), "", StandardCharsets.UTF_8);
        assertBpmnRefused(() -> bpmn.extractReferencedDecisionKeys(xml));
        assertBpmnRefused(() -> bpmn.extractPortalTasks(xml));
        assertBpmnRefused(() -> bpmn.extractBlockReferences(xml));
        assertBpmnRefused(() -> bpmn.extractPrecheckBlocks(xml));
        assertBpmnRefused(() -> bpmn.extractStartVariables(xml, "p"));
    }

    @Test
    void dmnExternalDtd_isRefusedWithoutAnyRequest() {
        String xml = "<?xml version=\"1.0\"?>" + externalDtd()
                + "<definitions xmlns=\"https://www.omg.org/spec/DMN/20191111/MODEL/\" id=\"d\" name=\"n\" namespace=\"t\"/>";
        assertThatThrownBy(() -> dmn.extractDecisionKey(xml.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(InvalidDmnException.class)
                .hasMessageContaining("DOCTYPE");
        assertThat(requests).hasValue(0);
    }

    @Test
    void bpmnWithoutDoctype_isStillRead() {
        assertThat(bpmn.extractProcessDefinitionKey(bpmn("<!-- <!DOCTYPE x> -->", "", StandardCharsets.UTF_8))).isEqualTo("p");
    }

    private void assertBpmnRefused(ThrowingCallable reading) {
        assertThatThrownBy(reading).isInstanceOf(InvalidBpmnException.class).hasMessageContaining("DOCTYPE");
        assertThat(requests).hasValue(0);
    }

    private String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/x";
    }

    private String externalDtd() {
        return "<!DOCTYPE definitions SYSTEM \"" + url() + "\">";
    }

    private String externalEntity() {
        return "<!DOCTYPE definitions [<!ENTITY x SYSTEM \"" + url() + "\">]>";
    }

    private static byte[] bpmn(String prolog, String documentation, Charset charset) {
        return ("<?xml version=\"1.0\" encoding=\"" + charset.name() + "\"?>" + prolog
                + "<definitions xmlns=\"http://www.omg.org/spec/BPMN/20100524/MODEL\" targetNamespace=\"t\">"
                + "<process id=\"p\" isExecutable=\"true\"><documentation>" + documentation + "</documentation>"
                + "<startEvent id=\"s\"/></process></definitions>").getBytes(charset);
    }
}
