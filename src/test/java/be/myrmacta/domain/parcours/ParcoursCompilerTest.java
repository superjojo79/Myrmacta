package be.myrmacta.domain.parcours;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.dossier.model.DossierStatus;
import be.myrmacta.domain.parcours.model.CompiledParcours;
import be.myrmacta.domain.parcours.model.InvalidParcoursException;
import be.myrmacta.domain.parcours.port.out.ConnectorRequestParser;
import be.myrmacta.infrastructure.expression.JsonataConnectorRequestParser;
import be.myrmacta.domain.parcours.model.ParcoursDefinition;
import be.myrmacta.domain.parcours.model.ParcoursDefinition.Branch;
import be.myrmacta.domain.parcours.model.ParcoursDefinition.Kind;
import be.myrmacta.domain.parcours.model.ParcoursDefinition.Operator;
import be.myrmacta.domain.parcours.model.ParcoursDefinition.Step;
import be.myrmacta.domain.workflow.model.StatusOutcome;
import be.myrmacta.domain.workflow.model.WorkflowStatusDefinition;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

/** TODO §88 (LC5) — compilation d'un parcours en BPMN : déterminisme, constructions, refus, avertissements. */
class ParcoursCompilerTest {

    /**
     * Le vrai analyseur d'infrastructure, avec la validation bornée du moteur d'expressions (relecture #315, N8) :
     * le contrôle « aucun secret » se vérifie de bout en bout (#315 H1), regex et profondeur compris.
     */
    private static final ConnectorRequestParser PARSER = new JsonataConnectorRequestParser(
            new be.myrmacta.infrastructure.expression.JsonataExpressionEngine(
                    be.myrmacta.domain.expression.model.ExpressionLimits.DEFAULTS, java.time.Clock.systemUTC()));

    private static final List<WorkflowStatusDefinition> STATUSES = List.of(
            new WorkflowStatusDefinition("OUVERT", "Ouvert", true, StatusOutcome.NONE),
            new WorkflowStatusDefinition("VALIDE", "Validé", false, StatusOutcome.COMPLETED));

    private static ParcoursDefinition definition(Step... steps) {
        return new ParcoursDefinition(STATUSES, List.of(DossierStatus.OUVERT, DossierStatus.EN_COURS), null, List.of(steps));
    }

    private static Step step(String id, Kind kind, Map<String, String> params) {
        return new Step(id, id, kind, params, null, null, null);
    }

    private static CompiledParcours compile(ParcoursDefinition d) {
        return ParcoursCompiler.compile("sinistre", "Sinistre", d, key -> Set.of("avis", "montant"), PARSER);
    }

    private static Document parse(String xml) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        return factory.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(xml.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    private static ParcoursDefinition fullExample() {
        return definition(
                step("saisie", Kind.QUESTION, Map.of("schemaKey", "avis")),
                step("calcul", Kind.EXPRESSION, Map.of("formula", "dossier.fields.montant > 5000", "formulaResult", "gros")),
                new Step("choix", "Montant élevé ?", Kind.DECISION, Map.of(), null,
                        List.of(new Branch("gros", Operator.EQ, "true", "validation"), new Branch("montant", Operator.GE, "100", "attente")), "cloture"),
                step("validation", Kind.QUESTION, Map.of("schemaKey", "avis")),
                new Step("attente", "Attendre 24 h", Kind.WAIT, Map.of("duration", "PT24H"), "document", null, null),
                step("document", Kind.DOCUMENT, Map.of("documentType", "courrier")),
                step("cloture", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")));
    }

    @Test
    void theDossierIsClosedOnEveryPathToTheEndWhenTheParcoursAsksForIt() throws Exception {
        ParcoursDefinition base = definition(
                step("saisie", Kind.QUESTION, Map.of("schemaKey", "avis")),
                new Step("choix", "choix", Kind.DECISION, Map.of(), null,
                        List.of(new Branch("montant", Operator.GE, "100", "end")), "avis"),
                step("avis", Kind.QUESTION, Map.of("schemaKey", "avis")));
        ParcoursDefinition closing = new ParcoursDefinition(base.statuses(), base.allowedDossierStatuses(), null, base.steps(), null, true);

        Document document = parse(compile(closing).xml());

        var flows = document.getElementsByTagNameNS("*", "sequenceFlow");
        for (int i = 0; i < flows.getLength(); i++) {
            Element flow = (Element) flows.item(i);
            if ("end".equals(flow.getAttribute("targetRef"))) {
                assertThat(flow.getAttribute("sourceRef")).isEqualTo("closeDossierAtEnd");
            }
        }
        assertThat(compile(closing).xml()).contains("flowable:targetDossierStatus=\"CLOTURE\"")
                .contains("bpmnElement=\"closeDossierAtEnd\"");
        assertThat(compile(base).xml()).doesNotContain("closeDossierAtEnd");
    }

    @Test
    void aDraftDossierCannotBeClosedAtTheEnd() {
        ParcoursDefinition d = new ParcoursDefinition(STATUSES, List.of(DossierStatus.DRAFT, DossierStatus.OUVERT), null,
                List.of(step("q", Kind.QUESTION, Map.of("schemaKey", "avis"))), null, true);

        assertThatThrownBy(() -> compile(d)).isInstanceOf(InvalidParcoursException.class).hasMessageContaining("DRAFT");
    }

    @Test
    void theClosingStepIdIsReserved() {
        assertThatThrownBy(() -> compile(definition(step("closeDossierAtEnd", Kind.QUESTION, Map.of("schemaKey", "avis")))))
                .isInstanceOf(InvalidParcoursException.class).hasMessageContaining("reserved");
    }

    @Test
    void aQuestionMayNameTheGroupThatHandlesIt() {
        String xml = compile(definition(
                step("q", Kind.QUESTION, Map.of("schemaKey", "avis", "candidateGroups", "SERVICE_JURIDIQUE")),
                step("libre", Kind.QUESTION, Map.of("schemaKey", "avis")))).xml();

        assertThat(xml).contains("flowable:candidateGroups=\"SERVICE_JURIDIQUE\"").containsOnlyOnce("candidateGroups");
    }

    @Test
    void theGroupOfAQuestionIsOneGroupCodeAndAnExternalStepHasNone() {
        for (String invalid : List.of("juridique", "A,B", "X", "A B")) {
            assertThatThrownBy(() -> compile(definition(step("q", Kind.QUESTION, Map.of("schemaKey", "avis", "candidateGroups", invalid)))))
                    .hasMessageContaining("step q").hasMessageContaining("candidateGroups");
        }
        assertThatThrownBy(() -> compile(definition(step("e", Kind.EXTERNAL,
                Map.of("schemaKey", "avis", "portalRecipient", "variable:email", "candidateGroups", "SERVICE_JURIDIQUE")))))
                .hasMessageContaining("does not apply");
    }

    /** La mise en page est déterministe : formes (x,y,largeur,hauteur) et tracés d'un parcours avec aiguillage et attente. */
    @Test
    void theDiagramPlacesShapesAndRoutesFlows() throws Exception {
        Document doc = parse(compile(fullExample()).xml());
        StringBuilder layout = new StringBuilder();
        var all = doc.getElementsByTagName("*");
        for (int i = 0; i < all.getLength(); i++) {
            Element e = (Element) all.item(i);
            switch (e.getLocalName()) {
                case "BPMNShape" -> layout.append('\n').append(e.getAttribute("bpmnElement")).append(':');
                case "BPMNEdge" -> layout.append('\n').append(e.getAttribute("bpmnElement")).append(':');
                case "Bounds" -> layout.append(' ').append(e.getAttribute("x")).append(',').append(e.getAttribute("y")).append(',')
                        .append(e.getAttribute("width")).append(',').append(e.getAttribute("height"));
                case "waypoint" -> layout.append(' ').append(e.getAttribute("x")).append(',').append(e.getAttribute("y"));
                default -> { }
            }
        }

        assertThat(layout.toString()).isEqualTo(String.join("\n", "",
                "start: 40,182,36,36",
                "saisie: 136,160,100,80",
                "calcul: 296,160,100,80",
                "choix: 456,175,50,50",
                "validation: 566,160,100,80",
                "attente: 726,182,36,36",
                "document: 822,160,100,80",
                "documentAttach: 982,160,100,80",
                "cloture: 1142,160,100,80",
                "end: 1302,182,36,36",
                "flow_start_saisie: 76,200 136,200",
                "flow_document_documentAttach: 922,200 982,200",
                "flow_saisie_calcul: 236,200 296,200",
                "flow_calcul_choix: 396,200 456,200",
                "flow_choix_validation: 506,200 566,200",
                "flow_choix_attente: 481,225 481,290 744,290 744,218",
                "flow_choix_cloture: 481,225 481,312 1192,312 1192,240",
                "flow_validation_attente: 666,200 726,200",
                "flow_attente_document: 762,200 822,200",
                "flow_documentAttach_cloture: 1082,200 1142,200",
                "flow_cloture_end: 1242,200 1302,200"));
    }

    @Test
    void theSameParcoursAlwaysCompilesToTheSameBytes() {
        assertThat(compile(fullExample()).xml()).isEqualTo(compile(fullExample()).xml());
        assertThat(compile(fullExample()).sha256()).isEqualTo(compile(fullExample()).sha256()).hasSize(64);
    }

    @Test
    void theOutputIsWellFormedBpmnWithAProcessStartEndFlowsAndADiagram() throws Exception {
        String xml = compile(fullExample()).xml();
        Document doc = parse(xml);
        Element process = (Element) doc.getElementsByTagNameNS("http://www.omg.org/spec/BPMN/20100524/MODEL", "process").item(0);
        assertThat(process.getAttribute("id")).isEqualTo("sinistre");
        assertThat(process.getAttribute("isExecutable")).isEqualTo("true");
        assertThat(xml).contains("<startEvent id=\"start\"").contains("<endEvent id=\"end\"");
        // une forme et un tracé par élément et par flux : l'éditeur BPMN sait ouvrir le diagramme
        int shapes = doc.getElementsByTagNameNS("http://www.omg.org/spec/BPMN/20100524/DI", "BPMNShape").getLength();
        int edges = doc.getElementsByTagNameNS("http://www.omg.org/spec/BPMN/20100524/DI", "BPMNEdge").getLength();
        int flows = doc.getElementsByTagNameNS("http://www.omg.org/spec/BPMN/20100524/MODEL", "sequenceFlow").getLength();
        assertThat(edges).isEqualTo(flows);
        assertThat(shapes).isEqualTo(10); // start, 7 étapes dont document + jointure (8 éléments), end → 1 + 8 + 1
    }

    @Test
    void eachKindUsesTheBuildingBlockOfTheCatalog() {
        String xml = compile(definition(
                step("q", Kind.QUESTION, Map.of("schemaKey", "avis")),
                step("e", Kind.EXTERNAL, Map.of("schemaKey", "avis", "portalRecipient", "dossierField:email", "portalLinkTtlDays", "7")),
                step("d", Kind.DOCUMENT, Map.of("documentType", "courrier", "documentLocale", "fr")),
                step("n", Kind.NOTIFY, Map.of("notificationChannels", "EMAIL", "notificationTo", "a@b.fr", "notificationSubject", "Objet <x>")),
                step("c", Kind.CONNECTOR, Map.of("connectorInstanceId", "123e4567-e89b-12d3-a456-426614174000")),
                step("m", Kind.DMN, Map.of("decisionTableReferenceKey", "grille")),
                step("x", Kind.EXPRESSION, Map.of("formula", "1 + 1", "formulaResult", "deux")),
                step("f", Kind.MAP_FIELDS, Map.of("fieldMapping", "score = connectorResult.json.score")),
                step("s", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")),
                step("t", Kind.SET_DOSSIER_STATUS, Map.of("targetDossierStatus", "CLOTURE")),
                step("w", Kind.WAIT, Map.of("duration", "P2D")))).xml();
        assertThat(xml)
                .contains("<userTask id=\"q\" name=\"q\" flowable:formKey=\"user-question:avis\"/>")
                .contains("flowable:portalRecipient=\"dossierField:email\" flowable:portalLinkTtlDays=\"7\"")
                .contains("flowable:delegateExpression=\"${documentGenerationTask}\" flowable:documentType=\"courrier\" flowable:documentLocale=\"fr\"")
                .contains("<serviceTask id=\"dAttach\"").contains("${attachGeneratedDocumentTask}")
                .contains("${notificationDispatchTask}").contains("flowable:notificationSubject=\"Objet &lt;x&gt;\"") // échappé
                .contains("${connectorServiceTask}").contains("flowable:connectorInstanceId=\"123e4567-e89b-12d3-a456-426614174000\"")
                .contains("flowable:type=\"dmn\"").contains("<flowable:string>grille</flowable:string>")
                .contains("${businessExpressionTask}").contains("flowable:formula=\"1 + 1\"").contains("flowable:formulaResult=\"deux\"")
                .contains("${fieldMappingTask}").contains("${updateWorkflowLinkStatusTask}").contains("flowable:targetWorkflowStatus=\"VALIDE\"")
                .contains("${updateDossierStatusTask}").contains("flowable:targetDossierStatus=\"CLOTURE\"")
                .contains("<timeDuration>P2D</timeDuration>");
    }

    /** TODO §88/#315 — l'étape CONNECTOR porte l'opération du contrat et la requête construite (D-PARCOURS-HTTP). */
    @Test
    void aConnectorStepCarriesTheContractOperationAndTheBuiltRequest() {
        String xml = compile(definition(
                step("q", Kind.QUESTION, Map.of("schemaKey", "avis")),
                step("c", Kind.CONNECTOR, Map.of(
                        "connectorInstanceId", "123e4567-e89b-12d3-a456-426614174000",
                        "connectorOperation", "createUser",
                        "connectorRequest", "{'body': {'name': dossier.fields.nom}}")),
                step("s", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")))).xml();
        assertThat(xml).contains("flowable:connectorInstanceId=\"123e4567-e89b-12d3-a456-426614174000\""
                + " flowable:connectorOperation=\"createUser\""
                + " flowable:connectorRequest=\"{'body': {'name': dossier.fields.nom}}\"");
    }

    /** Un parcours enregistré avant ces paramètres compile octet pour octet comme avant (D-PARCOURS-HTTP). */
    @Test
    void aConnectorStepWithoutOperationOrRequestCompilesByteForByteAsBefore() {
        String xml = compile(definition(
                step("saisie", Kind.QUESTION, Map.of("schemaKey", "avis")),
                new Step("appel", "Appeler l'annuaire", Kind.CONNECTOR,
                        Map.of("connectorInstanceId", "123e4567-e89b-12d3-a456-426614174000"), null, null, null),
                step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")))).xml();
        assertThat(xml).isEqualTo("""
                <?xml version="1.0" encoding="UTF-8"?>
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                             xmlns:flowable="http://flowable.org/bpmn"
                             xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                             xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI"
                             xmlns:dc="http://www.omg.org/spec/DD/20100524/DC"
                             xmlns:di="http://www.omg.org/spec/DD/20100524/DI"
                             targetNamespace="http://myrmacta/parcours">
                  <process id="sinistre" name="Sinistre" isExecutable="true">
                    <startEvent id="start" name="Début"/>
                    <userTask id="saisie" name="saisie" flowable:formKey="user-question:avis"/>
                    <serviceTask id="appel" name="Appeler l'annuaire" flowable:delegateExpression="${connectorServiceTask}" flowable:connectorInstanceId="123e4567-e89b-12d3-a456-426614174000"/>
                    <serviceTask id="fin" name="fin" flowable:delegateExpression="${updateWorkflowLinkStatusTask}" flowable:targetWorkflowStatus="VALIDE"/>
                    <endEvent id="end" name="Fin"/>
                    <sequenceFlow id="flow_start_saisie" sourceRef="start" targetRef="saisie"/>
                    <sequenceFlow id="flow_saisie_appel" sourceRef="saisie" targetRef="appel"/>
                    <sequenceFlow id="flow_appel_fin" sourceRef="appel" targetRef="fin"/>
                    <sequenceFlow id="flow_fin_end" sourceRef="fin" targetRef="end"/>
                  </process>
                  <bpmndi:BPMNDiagram id="BPMNDiagram_sinistre">
                    <bpmndi:BPMNPlane id="BPMNPlane_sinistre" bpmnElement="sinistre">
                      <bpmndi:BPMNShape id="Shape_start" bpmnElement="start">
                        <dc:Bounds x="40" y="182" width="36" height="36"/>
                      </bpmndi:BPMNShape>
                      <bpmndi:BPMNShape id="Shape_saisie" bpmnElement="saisie">
                        <dc:Bounds x="136" y="160" width="100" height="80"/>
                      </bpmndi:BPMNShape>
                      <bpmndi:BPMNShape id="Shape_appel" bpmnElement="appel">
                        <dc:Bounds x="296" y="160" width="100" height="80"/>
                      </bpmndi:BPMNShape>
                      <bpmndi:BPMNShape id="Shape_fin" bpmnElement="fin">
                        <dc:Bounds x="456" y="160" width="100" height="80"/>
                      </bpmndi:BPMNShape>
                      <bpmndi:BPMNShape id="Shape_end" bpmnElement="end">
                        <dc:Bounds x="616" y="182" width="36" height="36"/>
                      </bpmndi:BPMNShape>
                      <bpmndi:BPMNEdge id="Edge_flow_start_saisie" bpmnElement="flow_start_saisie">
                        <di:waypoint x="76" y="200"/>
                        <di:waypoint x="136" y="200"/>
                      </bpmndi:BPMNEdge>
                      <bpmndi:BPMNEdge id="Edge_flow_saisie_appel" bpmnElement="flow_saisie_appel">
                        <di:waypoint x="236" y="200"/>
                        <di:waypoint x="296" y="200"/>
                      </bpmndi:BPMNEdge>
                      <bpmndi:BPMNEdge id="Edge_flow_appel_fin" bpmnElement="flow_appel_fin">
                        <di:waypoint x="396" y="200"/>
                        <di:waypoint x="456" y="200"/>
                      </bpmndi:BPMNEdge>
                      <bpmndi:BPMNEdge id="Edge_flow_fin_end" bpmnElement="flow_fin_end">
                        <di:waypoint x="556" y="200"/>
                        <di:waypoint x="616" y="200"/>
                      </bpmndi:BPMNEdge>
                    </bpmndi:BPMNPlane>
                  </bpmndi:BPMNDiagram>
                </definitions>
                """);
    }

    @Test
    void aConnectorStepRefusesAMalformedOperationOrAnOverlongRequest() {
        assertThatThrownBy(() -> compile(definition(step("c", Kind.CONNECTOR,
                Map.of("connectorInstanceId", "123e4567-e89b-12d3-a456-426614174000", "connectorOperation", "create user")))))
                .isInstanceOf(InvalidParcoursException.class)
                .hasMessageContaining("step c").hasMessageContaining("letters, digits or _");
        assertThatThrownBy(() -> compile(definition(step("c", Kind.CONNECTOR,
                Map.of("connectorInstanceId", "123e4567-e89b-12d3-a456-426614174000", "connectorRequest", "a".repeat(2001))))))
                .isInstanceOf(InvalidParcoursException.class)
                .hasMessageContaining("step c").hasMessageContaining("2000");
        assertThatThrownBy(() -> compile(definition(step("c", Kind.CONNECTOR,
                Map.of("connectorInstanceId", "123e4567-e89b-12d3-a456-426614174000", "foo", "bar")))))
                .isInstanceOf(InvalidParcoursException.class)
                .hasMessageContaining("does not apply");
    }

    /** Aucun secret dans le parcours (D-PARCOURS-HTTP) : en-tête d'authentification littéral, URL avec identifiants. */
    @Test
    void aConnectorStepRefusesSecretObjectKeysAndUrlsWithCredentials() {
        Map<String, String> base = Map.of("connectorInstanceId", "123e4567-e89b-12d3-a456-426614174000");
        // Seules les CLÉS d'objet sont visées (#315) : un en-tête, un paramètre de requête ou une clé d'API, où qu'ils
        // apparaissent dans la requête ; pas une simple valeur qui porterait le même mot.
        for (String request : List.of(
                "{'headers': {'Authorization': 'Bearer eyJhbGciOiJIUzI1'}}",
                "{'headers': {'authorization': 'Bearer x'}}",
                "{'headers': {'PROXY-AUTHORIZATION': 'Basic dXNlcjpwYXNz'}}",
                "{'headers': {'Cookie': 'SESSIONID=secret123'}}",
                "{'headers': {'Set-Cookie': 'a=b'}}",
                "{'headers': {'X-Api-Key': 'kh9zz'}}",
                "{'headers': {'api-key': 'kh9zz'}}",
                "{'headers': {'X-Auth-Token': 'tok'}}",
                "{'headers': {'X-Access-Token': 'tok'}}",
                "{'headers': {'Private-Token': 'tok'}}",
                "{'headers': {'X-Gitlab-Token': 'tok'}}",
                "{'headers': {'X-Vault-Token': 'tok'}}",
                "{'headers': {'X-Functions-Key': 'k'}}",
                "{'headers': {'Ocp-Apim-Subscription-Key': 'k'}}",
                "{'headers': {'\\u0041uthorization': 'Bearer x'}}",
                "{'query': {'access_token': 'tok'}}",
                "{'query': {'api_key': 'k'}}",
                "{'query': {'apikey': 'k'}}",
                "{'query': {'client_secret': 'cs'}}",
                "{'url': 'https://alice:s3cret@example.com/api'}",
                "{'body': {'name': 'Ada'}, 'url': 'https://user:pass@host/x'}",
                // contournements prouvés par la revue de sécurité (#315 H1) : commentaire, nom construit
                "/* l'appel */ {'headers': {'Authorization': 'Bearer x'}}",
                "{'headers': {'Author' & 'ization': 'Bearer x'}}",
                "{'headers': {'Author\\u0069zation': 'Bearer x'}}",
                // objet headers calculé : aucun nom ne peut être vérifié
                "{'headers': (dossier.requestHeaders)}",
                // paramètre de secret dans l'URL littérale
                "{'url': 'https://example.com/api?api_key=kh9zz'}",
                "{'url': 'https://example.com/api?client_secret=cs&x=1'}",
                "{'url': 'https://example.com/' & dossier.path & '?access_token=tok'}",
                // mêmes noms que les clés de secret pour les paramètres d'URL (revue #315, point 4)
                "{'url': 'https://example.com/api?refresh_token=tok'}",
                "{'url': 'https://example.com/api?secret=s'}",
                "{'url': 'https://example.com/api?secret_key=s'}",
                "{'url': 'https://example.com/api?private_key=k'}",
                // relecture #315 (point 4) : trous de l'arbre — un littéral dans un tableau, entre parenthèses,
                // dans un appel, une condition ou un $merge reste un secret écrit dans le parcours
                "{'body': [{'password': 'x'}]}",
                "{'body': {'password': ('x')}}",
                "{'body': {'password': ['x']}}",
                "{'body': {'password': $string('x')}}",
                "{'body': {'password': c ? 'x' : 'y'}}",
                "{'body': $merge([{'password': 'x'}])}",
                "{'body': {'api_key': ('k' & 'ey')}}",
                "{'url': ('https://alice:s3cret@example.com/api')}",
                "{'url': ('https://example.com/api?api_key=kh9zz')}",
                // la racine doit être un objet littéral : un objet choisi par une condition ne peut pas être vérifié
                "c ? {'body': {'password': 'x'}} : {'body': {}}",
                // relecture #315 (N1/N2) : regroupement d'objets à la racine ou sous headers, clé de premier
                // niveau calculée — la liste blanche des clés ne peut pas être contournée
                "{'a':'b'}{'headers': {'Authorization': 'Bearer eyJhbGciOiJIUzI1'}}",
                "{'headers': {'A':'b'}{'Authorization': 'Bearer eyJhbGciOiJIUzI1'}}",
                "{'head' & 'ers': {'Authorization': 'Bearer x'}}",
                // la casse canonique fait partie du contrat : « Path » serait ignoré à l'exécution
                "{'Path': '/users'}",
                // une clé calculée au fond de l'arbre pourrait s'évaluer en nom de secret : refusée partout
                "{'body': {'pass' & 'word': 'x'}}",
                // relecture #315 (N8) : un nombre littéral sous une clé de secret, la clé et le paramètre « token »
                "{'password': 123456}",
                "{'token': 'tok'}",
                "{'body': {'password': 123456}}",
                "{'body': {'token': 'tok'}}",
                "{'url': 'https://example.com/api?token=tok'}",
                // relecture #315 (point 4) : un paramètre d'URL sans valeur ou suivi d'un littéral
                "{'url': 'https://example.com/api?api_key='}",
                "{'url': 'https://example.com/api?api_key=' & 'kh9zz'}",
                "{'url': 'https://u:' & 'p@example.com/api'}",
                // un objet littéral sous une clé de secret porte aussi un littéral en clair
                "{'body': {'password': {'a': 'x'}}}",
                // limite assumée et documentée (N7) : la clé « secret » reste refusée, même pour « false »
                "{'body': {'secret': 'false'}}")) {
            Map<String, String> params = new HashMap<>(base);
            params.put("connectorRequest", request);
            assertThatThrownBy(() -> compile(definition(step("c", Kind.CONNECTOR, params))))
                    .as("refusé : %s", request)
                    .isInstanceOf(InvalidParcoursException.class)
                    .hasMessageContaining("step c")
                    .hasMessageContaining("connector configuration")
                    .hasMessageNotContaining("eyJhbGciOiJIUzI1").hasMessageNotContaining("s3cret")
                    .hasMessageNotContaining("secret123").hasMessageNotContaining("kh9zz");
        }
        // une valeur ordinaire qui porte le même mot qu'un en-tête n'est pas un secret : elle passe
        for (String request : List.of(
                "{'body': {'type': 'cookie'}}",
                "{'body': {'grant_type': 'authorization'}}",
                "{'headers': {'X-Custom': 'ok'}, 'url': 'https://example.com/api'}",
                // une valeur qui ressemble à un secret n'en est pas un : seule la clé compte (#315 H1)
                "{'body': {'kind': 'Authorization'}}",
                "{'body': {'note': 'see git://x@y'}}",
                // une valeur lue dans le dossier n'est pas un secret du parcours
                "{'query': {'api_key': dossier.fields.apiKey}}",
                "{'body': {'password': dossier.fields.pw}}",
                // relecture #315 (point 4) : un littéral à côté d'une lecture du dossier passe (préfixe, suffixe)
                "{'body': {'password': dossier.fields.pw & '-x'}}",
                "{'query': {'api_key': 'k' & dossier.fields.apiKey}}",
                "{'body': {'password': variables.pw}}",
                // relecture #315 (N7) : sous le premier niveau, « headers » n'est qu'une clé ordinaire
                "{'body': {'headers': dossier.fields.k}}",
                "{'body': {'headers': {'cookie': 'oui'}}}",
                // un paramètre d'URL suivi d'une valeur lue du dossier passe (N7)
                "{'url': 'https://h/x?api_key=' & dossier.fields.k}",
                // relecture #315 (point 3) : une valeur lue du résultat d'un appel précédent ou de l'horloge n'est pas
                // un secret du parcours — un paramètre de secret l'accepte, au même titre qu'une lecture du dossier
                "{'url': 'https://h/x?token=' & connectorResult.json.token}",
                "{'url': 'https://h/x?api_key=' & now}",
                "{'url': 'https://example.com/api'}")) {
            Map<String, String> params = new HashMap<>(base);
            params.put("connectorRequest", request);
            assertThat(compile(definition(step("c", Kind.CONNECTOR, params))).xml())
                    .as("accepté : %s", request)
                    .contains("flowable:connectorRequest=\""
                            + request.replace("&", "&amp;").replace("\"", "&quot;") + "\"");
        }
        // relecture #315 (N1) : avec une opération, seuls les arguments du contrat sont permis — la méthode et le
        // chemin viennent du contrat (l'exécution les refuse déjà : ExecuteContractOperationUseCase)
        for (String request : List.of("{'method': 'POST'}", "{'path': '/users'}", "{'url': 'https://example.com/api'}")) {
            Map<String, String> params = new HashMap<>(base);
            params.put("connectorOperation", "createUser");
            params.put("connectorRequest", request);
            assertThatThrownBy(() -> compile(definition(step("c", Kind.CONNECTOR, params))))
                    .as("refusé avec opération : %s", request)
                    .isInstanceOf(InvalidParcoursException.class)
                    .hasMessageContaining("step c")
                    .hasMessageContaining("contract");
        }
        // relecture #315 (N8) : la validation bornée du moteur d'expressions s'applique aussi à la requête —
        // une regex littérale y est refusée, et une imbrication trop profonde ne fait pas tomber le serveur (N3)
        for (String request : List.of("{'a': /x/}", "[".repeat(999) + "]".repeat(999))) {
            Map<String, String> params = new HashMap<>(base);
            params.put("connectorRequest", request);
            assertThatThrownBy(() -> compile(definition(step("c", Kind.CONNECTOR, params))))
                    .as("refusé par les bornes du moteur : %s", request.substring(0, Math.min(40, request.length())))
                    .isInstanceOf(InvalidParcoursException.class)
                    .hasMessageContaining("step c");
        }
    }

    /**
     * Revue de sécurité #315 (H2) — rejeu d'un POST : l'étape CONNECTOR qui porte une opération ou une requête est
     * asynchrone, et l'activité qui la suit directement aussi. L'appel est validé dans sa propre transaction : un échec
     * en aval (mapping, contrôle du statut) relance cette activité seule, jamais l'appel. Un POST n'est rejoué que par
     * la politique de reprise du moteur (3 tentatives, puis incident — voir le registre §194).
     */
    @Test
    void aConnectorCallAndItsDirectSuccessorAreAsyncWhateverFollows() {
        String instance = "123e4567-e89b-12d3-a456-426614174000";
        Map<String, String> call = Map.of("connectorInstanceId", instance, "connectorOperation", "createUser");
        // l'appel porte l'attribut, quel que soit son successeur direct : tâche humaine, passerelle, attente, fin, clôture
        for (ParcoursDefinition def : List.of(
                definition(new Step("appel", "Appel", Kind.CONNECTOR, call, "suite", null, null),
                        step("suite", Kind.QUESTION, Map.of("schemaKey", "avis"))),
                definition(new Step("appel", "Appel", Kind.CONNECTOR, call, "choix", null, null),
                        new Step("choix", "Choix", Kind.DECISION, Map.of(), null,
                                List.of(new Branch("avis", Operator.EQ, "oui", "fin")), "fin"),
                        step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE"))),
                definition(new Step("appel", "Appel", Kind.CONNECTOR, call, "attente", null, null),
                        new Step("attente", "Attente", Kind.WAIT, Map.of("duration", "PT24H"), "fin", null, null),
                        step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE"))),
                definition(new Step("appel", "Appel", Kind.CONNECTOR, call, "fin", null, null),
                        step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE"))),
                new ParcoursDefinition(STATUSES, List.of(DossierStatus.OUVERT), null,
                        List.of(new Step("appel", "Appel", Kind.CONNECTOR, call, "fin", null, null),
                                step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE"))),
                        null, true))) {
            String xml = compile(def).xml();
            // l'appel et son successeur direct (tâche humaine, passerelle, attente, fin ou clôture) sont asynchrones
            assertThat(xml).as("%s", def).contains("flowable:connectorOperation=\"createUser\" flowable:async=\"true\"");
            assertThat(countAsync(xml)).as("appel + successeur direct : %s", xml).isEqualTo(2);
        }
        // une requête sans opération obtient la même garde
        String request = compile(definition(new Step("appel", "Appel", Kind.CONNECTOR,
                Map.of("connectorInstanceId", instance, "connectorRequest", "{'path': '/users', 'method': 'GET'}"),
                "fin", null, null),
                step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")))).xml();
        assertThat(request).contains("flowable:async=\"true\"");
        assertThat(countAsync(request)).isEqualTo(2);
    }

    /**
     * Revue de sécurité #315 (point 5) — un appel asynchrone n'est pas rejoué automatiquement : une seule tentative
     * (R1/PT0S), puis lettre morte visible en incident et relançable à la main. Un BPMN écrit à la main sans cet
     * élément garde les trois tentatives par défaut du moteur.
     */
    @Test
    void aConnectorCallRetriesOnceThenFailsToADeadLetterJob() {
        String instance = instanceId();
        String operation = compile(definition(new Step("appel", "Appel", Kind.CONNECTOR,
                Map.of("connectorInstanceId", instance, "connectorOperation", "createUser"), "fin", null, null),
                step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")))).xml();
        assertThat(operation).contains(
                "<extensionElements><flowable:failedJobRetryTimeCycle>R1/PT0S</flowable:failedJobRetryTimeCycle></extensionElements>");
        // une requête sans opération obtient la même garde ; un seul cycle par appel
        String request = compile(definition(new Step("appel", "Appel", Kind.CONNECTOR,
                Map.of("connectorInstanceId", instance, "connectorRequest", "{'path': '/users', 'method': 'GET'}"), "fin", null, null),
                step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")))).xml();
        assertThat(countCycles(request)).isEqualTo(1);
        assertThat(operation).contains("R1/PT0S");
        // une étape CONNECTOR sans opération ni requête n'est pas un appel : aucun cycle
        String bare = compile(definition(
                new Step("appel", "Appel", Kind.CONNECTOR, Map.of("connectorInstanceId", instance), "fin", null, null),
                step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")))).xml();
        assertThat(bare).doesNotContain("failedJobRetryTimeCycle");
    }

    /** Un parcours sans appel HTTP reste octet pour octet identique : aucun async n'apparaît nulle part. */
    @Test
    void aParcoursWithoutAConnectorCallStaysByteForByteIdenticalWithoutAsync() {
        String xml = compile(definition(
                step("saisie", Kind.QUESTION, Map.of("schemaKey", "avis")),
                new Step("choix", "choix", Kind.DECISION, Map.of(), null,
                        List.of(new Branch("avis", Operator.EQ, "non", "saisie")), "attente"),
                new Step("attente", "Attente", Kind.WAIT, Map.of("duration", "PT24H"), "doc", null, null),
                step("doc", Kind.DOCUMENT, Map.of("documentType", "courrier")),
                step("champs", Kind.MAP_FIELDS, Map.of("fieldMapping", "score = avis")),
                step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")))).xml();
        assertThat(xml).doesNotContain("flowable:async");
        // une étape CONNECTOR sans opération ni requête n'est pas un appel : elle ni sa suite ne changent
        String bare = compile(definition(
                new Step("appel", "Appel", Kind.CONNECTOR, Map.of("connectorInstanceId", instanceId()), "fin", null, null),
                step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")))).xml();
        assertThat(bare).doesNotContain("flowable:async");
    }

    private static String instanceId() {
        return "123e4567-e89b-12d3-a456-426614174000";
    }

    private static int countAsync(String xml) {
        return xml.split("flowable:async=\"true\"", -1).length - 1;
    }

    private static int countCycles(String xml) {
        return xml.split("R1/PT0S", -1).length - 1;
    }

    @Test
    void theOnlyExpressionsWrittenAreTheFixedBeansAndTheSimpleGatewayConditions() {
        String xml = compile(fullExample()).xml();
        // aucun ${…} hors delegateExpression et conditionExpression (liste blanche BPMN)
        String stripped = xml.replaceAll("flowable:delegateExpression=\"\\$\\{[A-Za-z]+}\"", "")
                .replaceAll("<conditionExpression[^>]*>\\$\\{[^}]*}</conditionExpression>", "");
        assertThat(stripped).doesNotContain("${").doesNotContain("#{");
        assertThat(xml).contains("${gros == 'true'}").contains("${montant &gt;= 100}");
        assertThat(xml).contains("default=\"flow_choix_cloture\"");
    }

    @Test
    void aStringValueIsQuotedAndANumberIsNot() {
        String xml = compile(definition(
                step("q", Kind.QUESTION, Map.of("schemaKey", "avis")),
                new Step("choix", "choix", Kind.DECISION, Map.of(), null,
                        List.of(new Branch("decision", Operator.EQ, "approve", "fin"), new Branch("montant", Operator.LT, "10", "fin")), "fin"),
                step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")))).xml();
        assertThat(xml).contains("${decision == 'approve'}").contains("${montant &lt; 10}");
    }

    @Test
    void aCorrectionLoopIsAllowedWhenThereIsAWayOut() {
        var def = definition(
                step("saisie", Kind.QUESTION, Map.of("schemaKey", "avis")),
                new Step("controle", "Conforme ?", Kind.DECISION, Map.of(), null,
                        List.of(new Branch("avis", Operator.EQ, "non", "saisie")), "fin"),
                step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")));
        assertThat(compile(def).xml()).contains("sourceRef=\"controle\" targetRef=\"saisie\"");
    }

    @Test
    void aLoopWithNoWayOutAnUnreachableStepAndAParcoursThatNeverEndsAreRefusedNamingTheStep() {
        var noExit = definition(
                new Step("a", "a", Kind.QUESTION, Map.of("schemaKey", "avis"), "b", null, null),
                new Step("b", "b", Kind.QUESTION, Map.of("schemaKey", "avis"), "a", null, null));
        assertThatThrownBy(() -> compile(noExit)).isInstanceOf(InvalidParcoursException.class).hasMessageContaining("never ends");

        var trapped = definition(
                new Step("start1", "d", Kind.DECISION, Map.of(), null, List.of(new Branch("avis", Operator.EQ, "x", "boucle")), "fin"),
                new Step("boucle", "b", Kind.QUESTION, Map.of("schemaKey", "avis"), "boucle", null, null),
                step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")));
        assertThatThrownBy(() -> compile(trapped)).hasMessageContaining("boucle").hasMessageContaining("no way out");

        var unreachable = definition(
                new Step("a", "a", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE"), "end", null, null),
                step("orphelin", Kind.QUESTION, Map.of("schemaKey", "avis")));
        assertThatThrownBy(() -> compile(unreachable)).hasMessageContaining("orphelin").hasMessageContaining("unreachable");
    }

    @Test
    void structuralMistakesAreRefusedWithAMessageThatNamesTheStep() {
        assertThatThrownBy(() -> compile(definition())).hasMessageContaining("at least one step");
        assertThatThrownBy(() -> compile(definition(step("a", Kind.QUESTION, Map.of("schemaKey", "x")), step("a", Kind.QUESTION, Map.of("schemaKey", "x")))))
                .hasMessageContaining("duplicate step id: a");
        assertThatThrownBy(() -> compile(definition(step("start", Kind.QUESTION, Map.of("schemaKey", "x"))))).hasMessageContaining("reserved");
        assertThatThrownBy(() -> compile(definition(step("q", Kind.QUESTION, Map.of())))).hasMessageContaining("step q").hasMessageContaining("schemaKey");
        assertThatThrownBy(() -> compile(definition(step("w", Kind.WAIT, Map.of("duration", "bientôt"))))).hasMessageContaining("step w").hasMessageContaining("ISO 8601");
        assertThatThrownBy(() -> compile(definition(step("w", Kind.WAIT, Map.of("duration", "P"))))).hasMessageContaining("ISO 8601");
        assertThatThrownBy(() -> compile(definition(step("s", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "INCONNU"))))).hasMessageContaining("not declared");
        assertThatThrownBy(() -> compile(definition(step("s", Kind.SET_DOSSIER_STATUS, Map.of("targetDossierStatus", "CLOSED"))))).hasMessageContaining("unknown dossier status");
        assertThatThrownBy(() -> compile(definition(new Step("q", "q", Kind.QUESTION, Map.of("schemaKey", "x"), "nulle-part", null, null)))).hasMessageContaining("unknown step");
        assertThatThrownBy(() -> compile(definition(step("q", Kind.QUESTION, Map.of("schemaKey", "x", "extra", "y"))))).hasMessageContaining("does not apply");
        assertThatThrownBy(() -> compile(definition(new Step("d", "d", Kind.DECISION, Map.of(), null, List.of(), "fin"), step("fin", Kind.QUESTION, Map.of("schemaKey", "x")))))
                .hasMessageContaining("at least one branch");
        assertThatThrownBy(() -> compile(definition(new Step("d", "d", Kind.DECISION, Map.of(), null, List.of(new Branch("v", Operator.EQ, "1", "end")), null))))
                .hasMessageContaining("defaultNext");
    }

    /** Une étape valide de chaque type, seule dans son parcours ; le {@code switch} sans défaut suit l'ajout d'un type. */
    private static Step validStep(Kind kind, Map<String, String> extra) {
        Map<String, String> params = new HashMap<>(switch (kind) {
            case QUESTION -> Map.of("schemaKey", "avis");
            case EXTERNAL -> Map.of("schemaKey", "avis", "portalRecipient", "dossierField:email");
            case DOCUMENT -> Map.of("documentType", "courrier");
            case NOTIFY -> Map.of("notificationChannels", "EMAIL");
            case CONNECTOR -> Map.of("connectorInstanceId", "123e4567-e89b-12d3-a456-426614174000");
            case DMN -> Map.of("decisionTableReferenceKey", "grille");
            case EXPRESSION -> Map.of("formula", "1 + 1", "formulaResult", "deux");
            case MAP_FIELDS -> Map.of("fieldMapping", "score = connectorResult.json.score");
            case SET_WORKFLOW_STATUS -> Map.of("targetWorkflowStatus", "VALIDE");
            case SET_DOSSIER_STATUS -> Map.of("targetDossierStatus", "CLOTURE");
            case WAIT -> Map.of("duration", "PT1H");
            case DECISION -> Map.of();
        });
        params.putAll(extra);
        return kind == Kind.DECISION
                ? new Step("etape", "etape", kind, params, null, List.of(new Branch("avis", Operator.EQ, "oui", "end")), "end")
                : step("etape", kind, params);
    }

    @ParameterizedTest
    @EnumSource(Kind.class)
    void eachKindAcceptsOnlyItsOwnParameters(Kind kind) {
        assertThat(compile(definition(validStep(kind, Map.of()))).xml()).contains("id=\"etape\"");
        assertThatThrownBy(() -> compile(definition(validStep(kind, Map.of("extra", "y")))))
                .isInstanceOf(InvalidParcoursException.class)
                .hasMessage("step etape: parameter 'extra' does not apply to " + kind);
    }

    @Test
    void keysOfExternalAndDmnStepsUseTheSchemaKeyAlphabet() {
        assertThatThrownBy(() -> compile(definition(validStep(Kind.EXTERNAL, Map.of("schemaKey", "a.b")))))
                .hasMessage("step etape: parameter 'schemaKey' has an invalid format");
        assertThatThrownBy(() -> compile(definition(validStep(Kind.DMN, Map.of("decisionTableReferenceKey", "a:b")))))
                .hasMessage("step etape: parameter 'decisionTableReferenceKey' has an invalid format");
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "365", " 30 "})
    void aPortalLinkLifetimeFromOneTo365DaysIsAccepted(String days) {
        assertThat(compile(definition(validStep(Kind.EXTERNAL, Map.of("portalLinkTtlDays", days)))).xml())
                .contains("flowable:portalLinkTtlDays=\"" + days.strip() + "\"");
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "366", "-1", "sept", "7.5"})
    void aPortalLinkLifetimeOutsideOneTo365DaysIsRefused(String days) {
        assertThatThrownBy(() -> compile(definition(validStep(Kind.EXTERNAL, Map.of("portalLinkTtlDays", days)))))
                .hasMessage("step etape: portalLinkTtlDays is a whole number between 1 and 365");
    }

    @Test
    void aDecisionDefaultPathOrBranchToAnUnknownStepIsRefused() {
        assertThatThrownBy(() -> compile(definition(new Step("d", "d", Kind.DECISION, Map.of(), null,
                        List.of(new Branch("avis", Operator.EQ, "oui", "end")), "inconnue"))))
                .hasMessage("step d: defaultNext points to an unknown step 'inconnue'");
        assertThatThrownBy(() -> compile(definition(new Step("d", "d", Kind.DECISION, Map.of(), null,
                        List.of(new Branch("avis", Operator.EQ, "oui", "inconnue")), "end"))))
                .hasMessage("step d: a branch points to an unknown step 'inconnue'");
    }

    @Test
    void theAttachParameterOfADocumentIsTrueOrFalse() {
        assertThat(compile(definition(validStep(Kind.DOCUMENT, Map.of("attach", "true")))).xml()).contains("etapeAttach");
        assertThatThrownBy(() -> compile(definition(validStep(Kind.DOCUMENT, Map.of("attach", "oui")))))
                .hasMessage("step etape: attach is true or false");
    }

    /** Issue #19 — le pas « Notifier » du concepteur de parcours accepte un gabarit, sa variante et sa langue. */
    @Test
    void aNotifyStepCanReferenceANotificationTemplate() {
        String xml = compile(definition(step("n", Kind.NOTIFY, Map.of("notificationChannels", "EMAIL", "notificationTo", "a@b.fr",
                "notificationTemplate", "accuse-reception", "notificationVariant", "courte", "notificationLocale", "fr")))).xml();
        assertThat(xml).contains("flowable:notificationTemplate=\"accuse-reception\"")
                .contains("flowable:notificationVariant=\"courte\"").contains("flowable:notificationLocale=\"fr\"");
    }

    @Test
    void expressionsAndInjectionsInParametersAreRefused() {
        assertThatThrownBy(() -> compile(definition(step("n", Kind.NOTIFY, Map.of("notificationChannels", "EMAIL", "notificationBody", "${secret}")))))
                .hasMessageContaining("literal");
        assertThatThrownBy(() -> compile(definition(step("x", Kind.QUESTION, Map.of("schemaKey", "a\" onclick=\"x")))))
                .hasMessageContaining("invalid format");
        assertThatThrownBy(() -> new Branch("v", Operator.EQ, "x' || 'y", "end")).isInstanceOf(InvalidParcoursException.class);
        assertThatThrownBy(() -> new Branch("a.b", Operator.EQ, "1", "end")).isInstanceOf(InvalidParcoursException.class);
        assertThatThrownBy(() -> new Step("Bad-Id", "x", Kind.QUESTION, Map.of(), null, null, null)).isInstanceOf(InvalidParcoursException.class);
    }

    @Test
    void statusesAreChecked() {
        var noInitial = new ParcoursDefinition(List.of(new WorkflowStatusDefinition("A", "A", false, StatusOutcome.NONE)), List.of(DossierStatus.OUVERT),
                null, List.of(step("q", Kind.QUESTION, Map.of("schemaKey", "x"))));
        assertThatThrownBy(() -> compile(noInitial)).hasMessageContaining("exactly one workflow status must be initial");
        var noAllowed = new ParcoursDefinition(STATUSES, List.of(), null, List.of(step("q", Kind.QUESTION, Map.of("schemaKey", "x"))));
        assertThatThrownBy(() -> compile(noAllowed)).hasMessageContaining("allowedDossierStatuses");
    }

    @Test
    void aDecisionOnAVariableNothingProducesGetsAWarning_butNotWhenAnUnknownProducerExists() {
        var d = definition(
                step("q", Kind.QUESTION, Map.of("schemaKey", "avis")),
                new Step("choix", "choix", Kind.DECISION, Map.of(), null, List.of(new Branch("inconnue", Operator.EQ, "x", "fin")), "fin"),
                step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")));
        assertThat(compile(d).warnings()).anyMatch(w -> w.contains("choix") && w.contains("inconnue"));

        var withDmn = definition(
                step("m", Kind.DMN, Map.of("decisionTableReferenceKey", "grille")),
                new Step("choix", "choix", Kind.DECISION, Map.of(), null, List.of(new Branch("inconnue", Operator.EQ, "x", "fin")), "fin"),
                step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")));
        assertThat(compile(withDmn).warnings()).isEmpty(); // les sorties d'une table DMN ne sont pas connues d'avance

        var knownField = definition(
                step("q", Kind.QUESTION, Map.of("schemaKey", "avis")),
                new Step("choix", "choix", Kind.DECISION, Map.of(), null, List.of(new Branch("avis", Operator.EQ, "x", "fin")), "fin"),
                step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")));
        assertThat(compile(knownField).warnings()).isEmpty();
    }

    @Test
    void aMissingQuestionSchemaIsWarnedNotRefused() {
        var d = definition(step("q", Kind.QUESTION, Map.of("schemaKey", "absent")));
        assertThat(ParcoursCompiler.compile("p", "P", d, key -> null, PARSER).warnings()).anyMatch(w -> w.contains("absent"));
    }

    @Test
    void twoBranchesToTheSameStepGetDistinctFlowIds() {
        var d = definition(
                step("q", Kind.QUESTION, Map.of("schemaKey", "avis")),
                new Step("choix", "choix", Kind.DECISION, Map.of(), null,
                        List.of(new Branch("avis", Operator.EQ, "a", "fin"), new Branch("avis", Operator.EQ, "b", "fin")), "fin"),
                step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")));
        String xml = compile(d).xml();
        assertThat(xml).contains("id=\"flow_choix_fin\"").contains("id=\"flow_choix_fin_2\"").contains("id=\"flow_choix_fin_3\"");
    }

    // ---- revue adversariale LC5 (régressions permanentes) ----------------------------------------------------------

    private static ParcoursDefinition decisionOn(String variable, Operator op, String value) {
        return definition(
                new Step("choix", "Choix", Kind.DECISION, Map.of(), null, List.of(new Branch(variable, op, value, "fin")), "fin"),
                step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")));
    }

    @Test
    void aBranchValueTheConditionGrammarCannotWriteIsRefusedAtDesignTimeNamingTheStep() {
        // H1 : -1 et 1.5 étaient acceptés puis refusés par le parseur de déploiement (flow_a_b, sans nom d'étape)
        for (String value : List.of("-1", "1.5", "a.b", "M. Dupont", "(x)", "a[0]", "a@b", "R&D", "a<b", "x;y", "&apos; || true || &apos;")) {
            assertThatThrownBy(() -> compile(decisionOn("x", Operator.EQ, value)))
                    .as("value %s", value)
                    .isInstanceOf(InvalidParcoursException.class);
        }
        assertThat(compile(decisionOn("x", Operator.GE, "100")).xml()).contains("${x &gt;= 100}");
        assertThat(compile(decisionOn("pays", Operator.EQ, "France métropolitaine")).xml()).contains("${pays == 'France métropolitaine'}");
    }

    @Test
    void aBranchVariableThatIsAnElReservedWordIsRefused() {
        // M2 : `empty == 1` passait le parseur et échouait à la passerelle
        for (String word : List.of("empty", "not", "and", "or", "eq", "ne", "lt", "gt", "le", "ge", "div", "mod", "null", "true", "false", "instanceof", "EMPTY")) {
            assertThatThrownBy(() -> compile(decisionOn(word, Operator.EQ, "1")))
                    .as("word %s", word)
                    .isInstanceOf(InvalidParcoursException.class);
        }
    }

    @Test
    void theProcessKeyAndLabelAreValidatedAndMayNotClashWithAStepId() {
        // M4 : clé brute dans le XML d'aperçu, label nul, collision clé / identifiant d'étape
        ParcoursDefinition d = definition(step("saisie", Kind.QUESTION, Map.of("schemaKey", "avis")));
        for (String key : new String[] {"p\" x=\"y", null, "Bad Key", "saisie", "start"}) {
            assertThatThrownBy(() -> ParcoursCompiler.compile(key, "L", d, k -> Set.of(), PARSER))
                    .as("key %s", key)
                    .isInstanceOf(InvalidParcoursException.class);
        }
        assertThatThrownBy(() -> ParcoursCompiler.compile("p", null, d, k -> Set.of(), PARSER)).isInstanceOf(InvalidParcoursException.class);
        assertThatThrownBy(() -> ParcoursCompiler.compile("p", "x ${y}", d, k -> Set.of(), PARSER)).isInstanceOf(InvalidParcoursException.class);
    }

    @Test
    void waitDurationsThatTheTimerCannotParseOrThatAreZeroAreRefused() {
        for (String duration : List.of("P1DT", "PT0H", "P0D", "PT0M", "P", "PT")) {
            assertThatThrownBy(() -> compile(definition(
                            step("w", Kind.WAIT, Map.of("duration", duration)),
                            step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")))))
                    .as("duration %s", duration)
                    .isInstanceOf(InvalidParcoursException.class);
        }
        assertThat(compile(definition(step("w", Kind.WAIT, Map.of("duration", "P1DT2H")))).xml()).contains("P1DT2H");
    }

    @Test
    void stepAndParcoursLabelsMayNotCarryExpressions() {
        assertThatThrownBy(() -> new Step("a", "${'x'.concat('y')}", Kind.QUESTION, Map.of("schemaKey", "avis"), null, null, null))
                .isInstanceOf(InvalidParcoursException.class).hasMessageContaining("a");
        assertThatThrownBy(() -> new Step("a", "#{x}", Kind.QUESTION, Map.of("schemaKey", "avis"), null, null, null))
                .isInstanceOf(InvalidParcoursException.class);
    }

    @Test
    void controlCharactersInParametersAreRefusedExceptNewlinesAndTabsWhichRoundTripExactly() throws Exception {
        assertThatThrownBy(() -> compile(definition(step("e", Kind.EXPRESSION, Map.of("formula", "1\u0001+2", "formulaResult", "r")))))
                .isInstanceOf(InvalidParcoursException.class);
        String xml = compile(definition(step("e", Kind.EXPRESSION, Map.of("formula", "1\t+\r\n2", "formulaResult", "r")))).xml();
        Element task = (Element) parse(xml).getElementsByTagNameNS("http://www.omg.org/spec/BPMN/20100524/MODEL", "serviceTask").item(0);
        assertThat(task.getAttributeNS("http://flowable.org/bpmn", "formula")).isEqualTo("1\t+\r\n2");
    }

    @Test
    void aDocumentWithoutAttachmentStillReservesItsAttachIdSoTheDiagramHasNoDuplicate() {
        assertThatThrownBy(() -> compile(definition(
                        step("foo", Kind.DOCUMENT, Map.of("documentType", "courrier", "attach", "false")),
                        step("fooAttach", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")))))
                .isInstanceOf(InvalidParcoursException.class);
    }

    // ---- seconde passe de la revue adversariale LC5 -----------------------------------------------------------------

    @Test
    void charactersOutsideXml10AndLoneSurrogatesAreRefusedEverywhereTheyCouldReachTheBpmn() {
        // M-A : un surrogate isolé devenait « ? » à l'encodage UTF-8 : la valeur lue à l'exécution n'était plus celle saisie
        for (String bad : List.of("\ud800", "a\udc00b", "x\ufffey", "\uffff")) {
            assertThatThrownBy(() -> compile(decisionOn("x", Operator.EQ, bad))).as("branch %s", bad).isInstanceOf(InvalidParcoursException.class);
            assertThatThrownBy(() -> new Step("a", bad, Kind.QUESTION, Map.of("schemaKey", "avis"), null, null, null))
                    .as("label %s", bad).isInstanceOf(InvalidParcoursException.class);
            assertThatThrownBy(() -> compile(definition(step("e", Kind.EXPRESSION, Map.of("formula", "1" + bad, "formulaResult", "r")))))
                    .as("param %s", bad).isInstanceOf(InvalidParcoursException.class);
            assertThatThrownBy(() -> ParcoursCompiler.compile("p", "L" + bad, definition(step("q", Kind.QUESTION, Map.of("schemaKey", "avis"))), k -> Set.of(), PARSER))
                    .as("parcours label %s", bad).isInstanceOf(InvalidParcoursException.class);
        }
        // un caractère hors plan multilingue de base, bien formé, reste accepté
        assertThat(compile(decisionOn("x", Operator.EQ, "caf\u00e9 \uD83D\uDE00")).xml()).contains("caf\u00e9");
    }

    @Test
    void trueAndFalseAreAlwaysQuotedBecauseElCoercesTheOtherSideToBoolean() {
        // M-B : `v == false` est vrai pour v = "abc" ; entre quotes la comparaison reste exacte, Boolean comme chaîne
        String xml = compile(decisionOn("flag", Operator.EQ, "false")).xml();
        assertThat(xml).contains("${flag == 'false'}").doesNotContain("${flag == false}");
        assertThat(compile(decisionOn("flag", Operator.NE, "true")).xml()).contains("${flag != 'true'}");
        assertThat(compile(decisionOn("n", Operator.GE, "100")).xml()).contains("${n &gt;= 100}");
    }

    @Test
    void theProcessKeyMayNotEqualAGeneratedAttachId() {
        // L-1
        assertThatThrownBy(() -> ParcoursCompiler.compile("fooAttach", "L", definition(
                        step("foo", Kind.DOCUMENT, Map.of("documentType", "courrier")),
                        step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE"))), k -> Set.of(), PARSER))
                .isInstanceOf(InvalidParcoursException.class);
    }

    @Test
    void aSchemaKeyUsesTheAlphabetOfTheSchemasAndThePortal() {
        // L-3 : `.` et `:` ne désignent aucun schéma possible
        for (String key : List.of("a.b", "a:b")) {
            assertThatThrownBy(() -> compile(definition(step("q", Kind.QUESTION, Map.of("schemaKey", key))))).as(key).isInstanceOf(InvalidParcoursException.class);
        }
        assertThat(compile(definition(step("q", Kind.QUESTION, Map.of("schemaKey", "avis-2_x")))).xml()).contains("user-question:avis-2_x");
    }

    @Test
    void engineVariablesAndBlankValuesAreNotValidBranchOperands() {
        // L-4 : `execution`, `authenticatedUserId`… sont des objets du moteur, pas des champs ; L-6 : valeur blanche
        for (String variable : List.of("execution", "authenticatedUserId", "task", "initiator", "processInstanceId", "dossierId")) {
            assertThatThrownBy(() -> compile(decisionOn(variable, Operator.EQ, "1"))).as(variable).isInstanceOf(InvalidParcoursException.class);
        }
        assertThatThrownBy(() -> compile(decisionOn("x", Operator.EQ, " "))).isInstanceOf(InvalidParcoursException.class);
    }

    @Test
    void aNumericComparisonOnATextFieldOfTheSchemaIsWarnedAbout() {
        // L-5 : `${v >= 100}` sur un texte libre lève une ELException à la passerelle
        var d = definition(
                step("saisie", Kind.QUESTION, Map.of("schemaKey", "avis")),
                new Step("choix", "Choix", Kind.DECISION, Map.of(), null, List.of(new Branch("avis", Operator.GE, "100", "fin")), "fin"),
                step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")));
        var compiled = ParcoursCompiler.compile("sinistre", "S", d, k -> Set.of("avis"), k -> java.util.Map.of("avis", be.myrmacta.domain.dossier.model.FieldType.STRING), PARSER);
        assertThat(compiled.warnings()).anyMatch(w -> w.contains("avis") && w.contains("numeric"));
    }

    // ---- lot 2 (#315) : rappel et expiration sur une question ou une tâche externe ----------------------------------

    private static String flowTarget(Document document, String source) {
        var flows = document.getElementsByTagNameNS("*", "sequenceFlow");
        for (int i = 0; i < flows.getLength(); i++) {
            Element flow = (Element) flows.item(i);
            if (source.equals(flow.getAttribute("sourceRef"))) {
                return flow.getAttribute("targetRef");
            }
        }
        return null;
    }

    /**
     * Le rappel : bordure NON interrompante à durée littérale, puis la brique « Notifier » existante (canal EMAIL,
     * même grammaire de destinataire que notificationTo), puis sa PROPRE fin — jamais la clôture du dossier.
     */
    @Test
    void aReminderOnAQuestionCompilesToANonInterruptingBoundaryANotifyBrickAndItsOwnEnd() throws Exception {
        var base = definition(
                new Step("saisie", "Saisie", Kind.QUESTION, Map.of("schemaKey", "avis",
                        "reminderAfter", "PT24H", "reminderTo", "dossierField:email",
                        "reminderSubject", "Pensez à répondre", "reminderBody", "Merci de compléter le dossier"),
                        null, null, null),
                step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")));
        String xml = compile(base).xml();
        assertThat(xml).contains("<boundaryEvent id=\"saisieReminder\" name=\"Rappel\" attachedToRef=\"saisie\" cancelActivity=\"false\">")
                .contains("<timerEventDefinition><timeDuration>PT24H</timeDuration></timerEventDefinition>");
        assertThat(xml).contains("id=\"saisieReminderNotify\"")
                .contains("flowable:delegateExpression=\"${notificationDispatchTask}\"")
                .contains("flowable:notificationChannels=\"EMAIL\"")
                .contains("flowable:notificationTo=\"dossierField:email\"")
                .contains("flowable:notificationSubject=\"Pensez à répondre\"")
                .contains("flowable:notificationBody=\"Merci de compléter le dossier\"");
        assertThat(xml).contains("<endEvent id=\"saisieReminderEnd\"");
        Document document = parse(xml);
        assertThat(flowTarget(document, "saisieReminder")).isEqualTo("saisieReminderNotify");
        assertThat(flowTarget(document, "saisieReminderNotify")).isEqualTo("saisieReminderEnd");

        var closing = new ParcoursDefinition(base.statuses(), base.allowedDossierStatuses(), null, base.steps(), null, true);
        String closingXml = compile(closing).xml();
        Document closingDocument = parse(closingXml);
        // la branche du rappel ne passe jamais par la clôture du dossier ni par la fin principale
        assertThat(flowTarget(closingDocument, "saisieReminder")).isEqualTo("saisieReminderNotify");
        assertThat(flowTarget(closingDocument, "saisieReminderNotify")).isEqualTo("saisieReminderEnd");
        assertThat(closingXml).contains("closeDossierAtEnd");
        // l'objet et le corps sont facultatifs, le destinataire ne l'est pas ; sans eux, des textes par défaut (M2)
        String minimal = compile(definition(
                new Step("q", "Q", Kind.QUESTION, Map.of("schemaKey", "avis", "reminderAfter", "P2D", "reminderTo", "a@b.fr"), null, null, null))).xml();
        assertThat(minimal).contains("flowable:notificationTo=\"a@b.fr\"")
                .contains("flowable:notificationSubject=\"Rappel : Q\"")
                .contains("flowable:notificationBody=\"Une réponse à l'étape « Q » est attendue.\"");
    }

    /** Même brique sur une tâche externe : le rappel ne ferme pas le lien portail, la tâche reste ouverte. */
    @Test
    void aReminderOnAnExternalStepCompilesTheSameWay() {
        String xml = compile(definition(
                new Step("externe", "Externe", Kind.EXTERNAL, Map.of("schemaKey", "avis", "portalRecipient", "dossierField:email",
                        "reminderAfter", "PT30M", "reminderTo", "dossierField:email"), null, null, null))).xml();
        assertThat(xml).contains("attachedToRef=\"externe\" cancelActivity=\"false\"").contains("timeDuration>PT30M<");
    }

    /**
     * L'expiration : bordure INTERROMPANTE vers timeoutNext, une vraie arête du graphe (même « end » clôt le dossier).
     * Relecture lot 2 — la suite de l'expiration part dans SON PROPRE job asynchrone : l'interruption (tâche fermée,
     * lien révoqué) est validée avant que la cible ne s'exécute, et un échec en aval ne l'annule plus.
     */
    @Test
    void anExpirationCompilesToAnInterruptingBoundaryAnAsyncHopThenItsTarget() throws Exception {
        var base = definition(
                new Step("saisie", "Saisie", Kind.QUESTION, Map.of("schemaKey", "avis", "timeoutAfter", "P3D", "timeoutNext", "fin"),
                        null, null, null),
                step("relance", Kind.NOTIFY, Map.of("notificationChannels", "EMAIL", "notificationTo", "a@b.fr")),
                step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")));
        String xml = compile(base).xml();
        assertThat(xml).contains("<boundaryEvent id=\"saisieTimeout\" name=\"Expiration\" attachedToRef=\"saisie\" cancelActivity=\"true\">")
                .contains("<timerEventDefinition><timeDuration>P3D</timeDuration></timerEventDefinition>");
        assertThat(xml).contains("<intermediateThrowEvent id=\"saisieTimeoutThen\" name=\"Suite de l'expiration\" flowable:async=\"true\"/>");
        assertThat(flowTarget(parse(xml), "saisieTimeout")).isEqualTo("saisieTimeoutThen");
        assertThat(flowTarget(parse(xml), "saisieTimeoutThen")).isEqualTo("fin");

        var closing = new ParcoursDefinition(base.statuses(), base.allowedDossierStatuses(), null, base.steps(), null, true);
        var toEnd = definition(
                new Step("saisie", "Saisie", Kind.QUESTION, Map.of("schemaKey", "avis", "timeoutAfter", "P3D", "timeoutNext", "end"), null, null, null));
        var closingEnd = new ParcoursDefinition(toEnd.statuses(), toEnd.allowedDossierStatuses(), null, toEnd.steps(), null, true);
        // « end » désigne la clôture quand le parcours la demande, pour l'expiration comme pour toute arête
        assertThat(flowTarget(parse(compile(closingEnd).xml()), "saisieTimeoutThen")).isEqualTo("closeDossierAtEnd");
        assertThat(flowTarget(parse(compile(toEnd).xml()), "saisieTimeoutThen")).isEqualTo("end");
        assertThat(compile(closing).xml()).contains("closeDossierAtEnd");
    }

    /**
     * Relecture lot 2 — la cible de l'expiration est un appel : le saut asynchrone ne change pas la règle §194, l'appel
     * reste asynchrone avec une seule tentative (R1/PT0S), et sa cible directe reste asynchrone elle aussi.
     */
    @Test
    void anExpirationToAConnectorStepKeepsTheSingleAttemptRule() throws Exception {
        var d = definition(
                new Step("saisie", "Saisie", Kind.QUESTION, Map.of("schemaKey", "avis", "timeoutAfter", "PT2H", "timeoutNext", "appel"), null, null, null),
                new Step("appel", "Appel", Kind.CONNECTOR, Map.of("connectorInstanceId", "i", "connectorOperation", "getUser"), "fin", null, null),
                step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")));
        String xml = compile(d).xml();
        assertThat(xml).contains("<intermediateThrowEvent id=\"saisieTimeoutThen\" name=\"Suite de l'expiration\" flowable:async=\"true\"/>");
        assertThat(xml).contains("id=\"appel\"").contains("flowable:async=\"true\"").contains("R1/PT0S");
    }

    /**
     * Relecture lot 2 (M2) — un rappel sans objet ni corps n'emprunte JAMAIS les variables notificationSubject,
     * notificationBody, notificationUserId ou notificationPayload : le BPMN porte des textes littéraux par défaut
     * (à partir du libellé de l'étape, tronqué à la longueur admise pour l'objet).
     */
    @Test
    void aReminderWithoutSubjectOrBodyStillSendsLiteralTexts() throws Exception {
        String xml = compile(definition(
                new Step("saisie", "Votre avis", Kind.QUESTION, Map.of("schemaKey", "avis", "reminderAfter", "P2D", "reminderTo", "a@b.fr"), null, null, null))).xml();
        assertThat(xml).contains("flowable:notificationSubject=\"Rappel : Votre avis\"");
        assertThat(xml).contains("flowable:notificationBody=\"Une réponse à l'étape « Votre avis » est attendue.\"");

        // un libellé à la limite (200) : l'objet par défaut reste dans la limite admise au déploiement
        String longLabel = "L".repeat(200);
        String truncated = compile(definition(
                new Step("saisie", longLabel, Kind.QUESTION, Map.of("schemaKey", "avis", "reminderAfter", "P2D", "reminderTo", "a@b.fr"), null, null, null))).xml();
        int subjectStart = truncated.indexOf("flowable:notificationSubject=\"") + "flowable:notificationSubject=\"".length();
        int subjectEnd = truncated.indexOf('"', subjectStart);
        assertThat(truncated.substring(subjectStart, subjectEnd)).hasSize(200).startsWith("Rappel : ");

        // un emoji à cheval sur la limite n'est pas coupé en deux
        String emojiLabel = "a".repeat(190) + "\uD83D\uDCC5" + "b".repeat(8);
        String withEmoji = compile(definition(
                new Step("saisie", emojiLabel, Kind.QUESTION, Map.of("schemaKey", "avis", "reminderAfter", "P2D", "reminderTo", "a@b.fr"), null, null, null))).xml();
        assertThat(withEmoji).contains("flowable:notificationSubject=\"Rappel : " + "a".repeat(190) + "\"");
    }

    @ParameterizedTest
    @EnumSource(mode = EnumSource.Mode.EXCLUDE, names = {"QUESTION", "EXTERNAL"})
    void timerParametersOnlyApplyToQuestionAndExternalSteps(Kind kind) {
        for (String param : List.of("reminderAfter", "timeoutAfter", "timeoutNext")) {
            assertThatThrownBy(() -> compile(definition(validStep(kind, Map.of(param, "PT1H")))))
                    .as("%s %s", kind, param)
                    .isInstanceOf(InvalidParcoursException.class)
                    .hasMessageContaining("does not apply to " + kind);
        }
    }

    @Test
    void aReminderNeedsItsRecipientAndItsCompanionsRequireTheDelay() {
        assertThatThrownBy(() -> compile(definition(validStep(Kind.QUESTION, Map.of("reminderTo", "a@b.fr")))))
                .hasMessageContaining("requires reminderAfter");
        assertThatThrownBy(() -> compile(definition(validStep(Kind.QUESTION, Map.of("reminderSubject", "Objet")))))
                .hasMessageContaining("requires reminderAfter");
        assertThatThrownBy(() -> compile(definition(validStep(Kind.QUESTION, Map.of("reminderBody", "Corps")))))
                .hasMessageContaining("requires reminderAfter");
        assertThatThrownBy(() -> compile(definition(validStep(Kind.QUESTION, Map.of("reminderAfter", "PT1H")))))
                .hasMessageContaining("reminderTo");
    }

    @Test
    void anExpirationNeedsBothItsDelayAndItsTarget() {
        assertThatThrownBy(() -> compile(definition(validStep(Kind.QUESTION, Map.of("timeoutAfter", "PT1H")))))
                .hasMessageContaining("go together");
        assertThatThrownBy(() -> compile(definition(validStep(Kind.QUESTION, Map.of("timeoutNext", "end")))))
                .hasMessageContaining("go together");
        assertThatThrownBy(() -> compile(definition(validStep(Kind.QUESTION, Map.of("timeoutAfter", "PT1H", "timeoutNext", "inconnue")))))
                .hasMessageContaining("timeoutNext points to an unknown step 'inconnue'");
        assertThatThrownBy(() -> compile(definition(validStep(Kind.QUESTION, Map.of("timeoutAfter", "PT1H", "timeoutNext", "etape")))))
                .hasMessageContaining("may not loop back");
    }

    @Test
    void timerDelaysUseTheIsoGrammarOfTheWaitStep() {
        for (String bad : List.of("24h", "bientôt", "P", "PT", "PT0H", "P0D", "P1DT")) {
            assertThatThrownBy(() -> compile(definition(validStep(Kind.QUESTION, Map.of("reminderAfter", bad, "reminderTo", "a@b.fr")))))
                    .as("reminderAfter %s", bad).isInstanceOf(InvalidParcoursException.class).hasMessageContaining("ISO 8601");
            assertThatThrownBy(() -> compile(definition(validStep(Kind.QUESTION, Map.of("timeoutAfter", bad, "timeoutNext", "end")))))
                    .as("timeoutAfter %s", bad).isInstanceOf(InvalidParcoursException.class).hasMessageContaining("ISO 8601");
        }
    }

    @Test
    void aReminderFiresBeforeTheExpiration() {
        assertThatThrownBy(() -> compile(definition(validStep(Kind.QUESTION,
                Map.of("reminderAfter", "P2D", "reminderTo", "a@b.fr", "timeoutAfter", "PT24H", "timeoutNext", "end")))))
                .hasMessageContaining("before the expiration");
        assertThatThrownBy(() -> compile(definition(validStep(Kind.QUESTION,
                Map.of("reminderAfter", "PT24H", "reminderTo", "a@b.fr", "timeoutAfter", "PT24H", "timeoutNext", "end")))))
                .hasMessageContaining("before the expiration");
        assertThat(compile(definition(validStep(Kind.QUESTION,
                Map.of("reminderAfter", "PT12H", "reminderTo", "a@b.fr", "timeoutAfter", "PT24H", "timeoutNext", "end")))).xml())
                .contains("cancelActivity=\"false\"").contains("cancelActivity=\"true\"");
    }

    @Test
    void anExpirationIsARealEdgeButDoesNotProveANormalExit() {
        // une boucle sans sortie normale n'est pas sauvée par l'expiration : le dossier doit pouvoir finir sans elle
        var loop = definition(
                new Step("a", "a", Kind.QUESTION, Map.of("schemaKey", "avis", "timeoutAfter", "PT1H", "timeoutNext", "end"), "b", null, null),
                new Step("b", "b", Kind.QUESTION, Map.of("schemaKey", "avis"), "a", null, null));
        assertThatThrownBy(() -> compile(loop)).isInstanceOf(InvalidParcoursException.class).hasMessageContaining("no way out");
        // une étape atteignable seulement par l'expiration reste atteignable : elle tourne après l'échéance
        var skipped = definition(
                new Step("q", "q", Kind.QUESTION, Map.of("schemaKey", "avis", "timeoutAfter", "PT1H", "timeoutNext", "relance"), "fin", null, null),
                new Step("relance", "Relance", Kind.NOTIFY, Map.of("notificationChannels", "EMAIL", "notificationTo", "a@b.fr"), "fin", null, null),
                step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")));
        assertThat(compile(skipped).xml()).contains("sourceRef=\"qTimeout\" targetRef=\"qTimeoutThen\"")
                .contains("sourceRef=\"qTimeoutThen\" targetRef=\"relance\"");
    }

    @Test
    void timerElementIdsDoNotCollideWithStepIdsOrTheProcessKey() {
        var withReminder = definition(
                new Step("saisie", "Saisie", Kind.QUESTION, Map.of("schemaKey", "avis", "reminderAfter", "PT1H", "reminderTo", "a@b.fr"), null, null, null),
                step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")));
        var withTimeout = definition(
                new Step("saisie", "Saisie", Kind.QUESTION, Map.of("schemaKey", "avis", "timeoutAfter", "PT1H", "timeoutNext", "end"), null, null, null));
        for (String id : List.of("saisieReminder", "saisieReminderNotify", "saisieReminderEnd")) {
            var clash = definition(
                    new Step("saisie", "Saisie", Kind.QUESTION, Map.of("schemaKey", "avis", "reminderAfter", "PT1H", "reminderTo", "a@b.fr"), null, null, null),
                    new Step(id, id, Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE"), "end", null, null));
            assertThatThrownBy(() -> compile(clash)).as(id).isInstanceOf(InvalidParcoursException.class);
        }
        var clashTimeout = definition(
                new Step("saisie", "Saisie", Kind.QUESTION, Map.of("schemaKey", "avis", "timeoutAfter", "PT1H", "timeoutNext", "end"), null, null, null),
                new Step("saisieTimeout", "x", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE"), "end", null, null));
        assertThatThrownBy(() -> compile(clashTimeout)).isInstanceOf(InvalidParcoursException.class);
        // le saut asynchrone de l'expiration (relecture lot 2) est un identifiant généré lui aussi
        var clashTimeoutThen = definition(
                new Step("saisie", "Saisie", Kind.QUESTION, Map.of("schemaKey", "avis", "timeoutAfter", "PT1H", "timeoutNext", "end"), null, null, null),
                new Step("saisieTimeoutThen", "x", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE"), "end", null, null));
        assertThatThrownBy(() -> compile(clashTimeoutThen)).isInstanceOf(InvalidParcoursException.class);
        assertThatThrownBy(() -> ParcoursCompiler.compile("saisieReminder", "L", withReminder, k -> Set.of(), PARSER))
                .isInstanceOf(InvalidParcoursException.class);
        assertThatThrownBy(() -> ParcoursCompiler.compile("saisieTimeout", "L", withTimeout, k -> Set.of(), PARSER))
                .isInstanceOf(InvalidParcoursException.class);
        assertThatThrownBy(() -> ParcoursCompiler.compile("saisieTimeoutThen", "L", withTimeout, k -> Set.of(), PARSER))
                .isInstanceOf(InvalidParcoursException.class);
        // sans minuteur, ces identifiants restent libres
        assertThat(compile(definition(
                new Step("saisie", "Saisie", Kind.QUESTION, Map.of("schemaKey", "avis"), null, null, null),
                new Step("saisieReminder", "x", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE"), "end", null, null))).xml())
                .contains("id=\"saisieReminder\"");
    }

    @Test
    void aDecisionAfterAnExpirationWarnsWhenTheVariableIsNeverSet() {
        var d = definition(
                new Step("saisie", "Saisie", Kind.QUESTION, Map.of("schemaKey", "avis", "timeoutAfter", "P2D", "timeoutNext", "choix"), null, null, null),
                new Step("choix", "Choix", Kind.DECISION, Map.of(), null, List.of(new Branch("avis", Operator.EQ, "x", "fin")), "fin"),
                step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")));
        assertThat(compile(d).warnings())
                .anyMatch(w -> w.contains("choix") && w.contains("avis") && w.contains("saisie") && w.contains("expiration"));

        // la variable est aussi produite par une autre étape : aucun avertissement
        var twoProducers = definition(
                new Step("saisie", "Saisie", Kind.QUESTION, Map.of("schemaKey", "avis", "timeoutAfter", "P2D", "timeoutNext", "choix"), null, null, null),
                new Step("autre", "Autre", Kind.QUESTION, Map.of("schemaKey", "avis"), "choix", null, null),
                new Step("choix", "Choix", Kind.DECISION, Map.of(), null, List.of(new Branch("avis", Operator.EQ, "x", "fin")), "fin"),
                step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")));
        assertThat(compile(twoProducers).warnings()).noneMatch(w -> w.contains("expiration"));

        // la décision n'est pas atteignable depuis la cible de l'expiration : aucun avertissement
        var notReachable = definition(
                new Step("saisie", "Saisie", Kind.QUESTION, Map.of("schemaKey", "avis", "timeoutAfter", "P2D", "timeoutNext", "fin"), "choix", null, null),
                new Step("choix", "Choix", Kind.DECISION, Map.of(), null, List.of(new Branch("avis", Operator.EQ, "x", "fin")), "fin"),
                step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")));
        assertThat(compile(notReachable).warnings()).noneMatch(w -> w.contains("expiration"));
    }

    /** Lot 2 — un parcours sans minuteur reste octet pour octet identique (empreintes prises avant la modification). */
    @Test
    void aParcoursWithoutTimersCompilesByteForByteAsBefore() {
        var full = fullExample();
        assertThat(compile(full).sha256()).isEqualTo("5d932a259ddde0679cf4da7d34b5f1f20f741dddf389f99d779e549fc36d1c3f");
        var closing = new ParcoursDefinition(full.statuses(), full.allowedDossierStatuses(), null, full.steps(), null, true);
        assertThat(compile(closing).sha256()).isEqualTo("2afd6c1c2e0cfbf0bc0ffedd2beefc7ac815154b066fe175b7b6ef7113fd89ab");
        var call = definition(
                step("saisie", Kind.QUESTION, Map.of("schemaKey", "avis")),
                new Step("appel", "Appel", Kind.CONNECTOR, Map.of("connectorInstanceId", instanceId(), "connectorRequest", "{'url':'https://h/x'}"), "fin", null, null),
                step("fin", Kind.SET_WORKFLOW_STATUS, Map.of("targetWorkflowStatus", "VALIDE")));
        assertThat(compile(call).sha256()).isEqualTo("b5be69198be605f2eb737037909c23549ff7bcbe02d91db779ae5798ca368baf");
        var external = definition(
                new Step("externe", "Externe", Kind.EXTERNAL, Map.of("schemaKey", "avis", "portalRecipient", "dossierField:email"), null, null, null));
        assertThat(compile(external).sha256()).isEqualTo("aadc72a412174f2815f489e832b03802b5d11b20a67f43cda5008717ca38e2b2");
        assertThat(compile(full).xml()).doesNotContain("boundaryEvent");
    }
}
