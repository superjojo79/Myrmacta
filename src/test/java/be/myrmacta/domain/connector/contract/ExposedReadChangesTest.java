package be.myrmacta.domain.connector.contract;

import static org.assertj.core.api.Assertions.assertThat;

import be.myrmacta.domain.connector.contract.ConnectorOperation.BodySpec;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Une opération exposée dont la définition change entre deux révisions du contrat est signalée ; le reste ne l'est pas. */
class ExposedReadChangesTest {

    private static final Map<String, Object> CLIENT = Map.of("type", "object", "properties", Map.of("id", Map.of("type", "string")));
    private static final UiReads READS = UiReads.parse(Map.of("getClient", List.of("RH"), "listClients", List.of("RH")));

    private static ConnectorOperation op(String id, String method, String path, Map<String, Object> responseSchema) {
        return new ConnectorOperation(id, method, path, null, Map.of("type", "object"), null, null, null,
                Map.of("200", new BodySpec("application/json", responseSchema)));
    }

    private static ContractDraft draft(Map<String, Map<String, Object>> schemas, ConnectorOperation... ops) {
        return new ContractDraft(schemas, List.of(ops));
    }

    private static List<String> changed(ContractDraft before, ContractDraft after) {
        return ExposedReadChanges.of(READS, before, after);
    }

    @Test
    void anIdenticalContractChangesNothing() {
        ContractDraft d = draft(Map.of(), op("getClient", "GET", "/c/{id}", CLIENT));
        assertThat(changed(d, draft(Map.of(), op("getClient", "GET", "/c/{id}", CLIENT)))).isEmpty();
    }

    @Test
    void aNewPathAMethodOrAResponseSchemaIsSignalled() {
        ContractDraft before = draft(Map.of(), op("getClient", "GET", "/c/{id}", CLIENT));
        assertThat(changed(before, draft(Map.of(), op("getClient", "GET", "/c/{id}/full", CLIENT)))).containsExactly("getClient");
        assertThat(changed(before, draft(Map.of(), op("getClient", "POST", "/c/{id}", CLIENT)))).containsExactly("getClient");
        Map<String, Object> wider = Map.of("type", "object", "properties", Map.of("id", Map.of("type", "string"), "iban", Map.of("type", "string")));
        assertThat(changed(before, draft(Map.of(), op("getClient", "GET", "/c/{id}", wider)))).containsExactly("getClient");
    }

    @Test
    void anInputSchemaChangeIsSignalled() {
        ConnectorOperation a = new ConnectorOperation("getClient", "GET", "/c", null, null, Map.of("type", "object"), null, null,
                Map.of("200", new BodySpec("application/json", CLIENT)));
        ConnectorOperation b = new ConnectorOperation("getClient", "GET", "/c", null, null,
                Map.of("type", "object", "properties", Map.of("q", Map.of("type", "string"))), null, null,
                Map.of("200", new BodySpec("application/json", CLIENT)));
        assertThat(changed(draft(Map.of(), a), draft(Map.of(), b))).containsExactly("getClient");
    }

    @Test
    void aSummaryChangeIsNotAChange() {
        ConnectorOperation a = new ConnectorOperation("getClient", "GET", "/c", "one", null, null, null, null,
                Map.of("200", new BodySpec("application/json", CLIENT)));
        ConnectorOperation b = new ConnectorOperation("getClient", "GET", "/c", "two", null, null, null, null,
                Map.of("200", new BodySpec("application/json", CLIENT)));
        assertThat(changed(draft(Map.of(), a), draft(Map.of(), b))).isEmpty();
    }

    @Test
    void aReferencedNamedSchemaChangeIsSignalledButAnUnrelatedOneIsNot() {
        Map<String, Object> ref = Map.of("$ref", "#/schemas/Client");
        Map<String, Map<String, Object>> v1 = Map.of("Client", CLIENT, "Other", Map.of("type", "string"));
        Map<String, Object> wider = Map.of("type", "object", "properties", Map.of("id", Map.of("type", "string"), "iban", Map.of("type", "string")));
        ConnectorOperation get = op("getClient", "GET", "/c/{id}", ref);
        assertThat(changed(draft(v1, get), draft(Map.of("Client", wider, "Other", Map.of("type", "string")), get)))
                .containsExactly("getClient");
        assertThat(changed(draft(v1, get), draft(Map.of("Client", CLIENT, "Other", Map.of("type", "number")), get))).isEmpty();
    }

    @Test
    void aSchemaReachedThroughAnotherSchemaCounts() {
        Map<String, Map<String, Object>> v1 = Map.of(
                "Client", Map.of("type", "object", "properties", Map.of("address", Map.of("$ref", "#/schemas/Address"))),
                "Address", Map.of("type", "object", "properties", Map.of("city", Map.of("type", "string"))));
        Map<String, Map<String, Object>> v2 = Map.of(
                "Client", v1.get("Client"),
                "Address", Map.of("type", "object", "properties", Map.of("city", Map.of("type", "string"), "geo", Map.of("type", "string"))));
        ConnectorOperation get = op("getClient", "GET", "/c", Map.of("$ref", "#/schemas/Client"));
        assertThat(changed(draft(v1, get), draft(v2, get))).containsExactly("getClient");
    }

    @Test
    void aCircularReferenceTerminates() {
        Map<String, Map<String, Object>> v1 = Map.of("Node", Map.of("type", "object", "properties", Map.of("next", Map.of("$ref", "#/schemas/Node"))));
        ConnectorOperation get = op("getClient", "GET", "/c", Map.of("$ref", "#/schemas/Node"));
        assertThat(changed(draft(v1, get), draft(v1, get))).isEmpty();
    }

    @Test
    void onlyExposedOperationsThatExistOnBothSidesAreCompared() {
        ContractDraft before = draft(Map.of(), op("getClient", "GET", "/a", CLIENT), op("other", "GET", "/o", CLIENT));
        ContractDraft after = draft(Map.of(), op("getClient", "GET", "/b", CLIENT), op("other", "GET", "/p", CLIENT));
        assertThat(changed(before, after)).containsExactly("getClient"); // « other » n'est pas exposée
        // retirée : l'appel est refusé (404), rien n'est servi de plus
        assertThat(changed(before, draft(Map.of(), op("other", "GET", "/o", CLIENT)))).isEmpty();
        // marquée avant d'être définie : la nouvelle révision la rend lisible
        assertThat(changed(draft(Map.of(), op("other", "GET", "/o", CLIENT)), after)).containsExactly("getClient");
    }

    @Test
    void resultsAreSortedAndNothingIsSignalledWithoutExposureOrWithoutPreviousContract() {
        ContractDraft before = draft(Map.of(), op("listClients", "GET", "/l", CLIENT), op("getClient", "GET", "/a", CLIENT));
        ContractDraft after = draft(Map.of(), op("listClients", "GET", "/l2", CLIENT), op("getClient", "GET", "/b", CLIENT));
        assertThat(changed(before, after)).containsExactly("getClient", "listClients");
        assertThat(ExposedReadChanges.of(UiReads.none(), before, after)).isEmpty();
        assertThat(ExposedReadChanges.of(READS, null, after)).containsExactly("getClient", "listClients");
        assertThat(ExposedReadChanges.of(READS, null, draft(Map.of(), op("other", "GET", "/o", CLIENT)))).isEmpty();
    }

    @Test
    void refsInsideListsAreFollowed() {
        Map<String, Object> viaAllOf = Map.of("allOf", List.of(Map.of("$ref", "#/schemas/Client")));
        Map<String, Object> wider = Map.of("type", "object", "properties", Map.of("id", Map.of("type", "string"), "iban", Map.of("type", "string")));
        ConnectorOperation get = op("getClient", "GET", "/c", viaAllOf);
        assertThat(changed(draft(Map.of("Client", CLIENT), get), draft(Map.of("Client", wider), get))).containsExactly("getClient");
    }

    @Test
    void aChainOfMoreReferencedSchemasThanTheBoundIsAlwaysSignalledAndAtTheBoundIsCompared() {
        for (int length : new int[] {499, 500}) {
            Map<String, Map<String, Object>> schemas = new java.util.LinkedHashMap<>();
            for (int i = 0; i < length; i++) {
                schemas.put("S" + i, Map.of("$ref", "#/schemas/S" + (i + 1)));
            }
            schemas.put("S" + length, Map.of("type", "string"));
            ConnectorOperation get = op("getClient", "GET", "/c", Map.of("$ref", "#/schemas/S0"));
            if (length == 499) {
                assertThat(changed(draft(schemas, get), draft(schemas, get))).isEmpty();
            } else {
                assertThat(changed(draft(schemas, get), draft(schemas, get))).containsExactly("getClient");
            }
        }
    }
}
