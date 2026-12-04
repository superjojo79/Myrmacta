package be.myrmacta.domain.connector.contract;

import static org.assertj.core.api.Assertions.assertThat;

import be.myrmacta.domain.connector.contract.ConnectorOperation.BodySpec;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** TODO §158, D-CONTRACT-REVISIONS : l'empreinte identifie le contenu, pas l'ordre des clés. */
class ContractDigestTest {

    private static ConnectorOperation op(String summary, Map<String, Object> schema, Boolean required) {
        return new ConnectorOperation("create", "POST", "/users/{id}", summary,
                Map.of("type", "object", "properties", Map.of("id", Map.of("type", "string")), "required", List.of("id")),
                Map.of("type", "object"), Map.of("type", "object"),
                new BodySpec("application/json", schema, required),
                Map.of("200", new BodySpec("application/json", Map.of("type", "string")), "404", new BodySpec("application/json", null), "default", new BodySpec("application/json", null)));
    }

    private static ContractDraft draft(String summary, Map<String, Object> schema, Boolean required) {
        return new ContractDraft(Map.of("A", Map.of("type", "integer", "minimum", 1)), List.of(op(summary, schema, required)));
    }

    private static final Map<String, Object> SCHEMA = Map.of("type", "object", "required", List.of("a"));

    @Test
    void isAStableSha256() {
        String digest = ContractDigest.of(draft("s", SCHEMA, true));

        assertThat(digest).matches("[0-9a-f]{64}").isEqualTo(ContractDigest.of(draft("s", SCHEMA, true)));
    }

    @Test
    void doesNotDependOnKeyOrder() {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("type", "object");
        a.put("required", List.of("a"));
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("required", List.of("a"));
        b.put("type", "object");

        assertThat(ContractDigest.of(draft("s", a, true))).isEqualTo(ContractDigest.of(draft("s", b, true)));
    }

    @Test
    void changesWithEveryPartOfTheContent() {
        String base = ContractDigest.of(draft("s", SCHEMA, true));

        assertThat(ContractDigest.of(draft("t", SCHEMA, true))).isNotEqualTo(base);
        assertThat(ContractDigest.of(draft("s", Map.of("type", "object", "required", List.of("b")), true))).isNotEqualTo(base);
        assertThat(ContractDigest.of(draft("s", SCHEMA, false))).isNotEqualTo(base);
        assertThat(ContractDigest.of(draft("s", SCHEMA, null))).isEqualTo(base);
        assertThat(ContractDigest.of(new ContractDraft(Map.of(), draft("s", SCHEMA, true).operations()))).isNotEqualTo(base);
        assertThat(ContractDigest.of(new ContractDraft(Map.of("A", Map.of("type", "integer", "minimum", 2)),
                draft("s", SCHEMA, true).operations()))).isNotEqualTo(base);
    }

    @Test
    void distinguishesValueTypesAndEscapesText() {
        ContractDraft number = new ContractDraft(Map.of("A", Map.of("const", 1)), List.of(op("s", SCHEMA, true)));
        ContractDraft text = new ContractDraft(Map.of("A", Map.of("const", "1")), List.of(op("s", SCHEMA, true)));
        ContractDraft bool = new ContractDraft(Map.of("A", Map.of("const", true)), List.of(op("s", SCHEMA, true)));
        ContractDraft quote = new ContractDraft(Map.of("A", Map.of("const", "a\"b")), List.of(op("s", SCHEMA, true)));
        ContractDraft slash = new ContractDraft(Map.of("A", Map.of("const", "a\\b")), List.of(op("s", SCHEMA, true)));
        ContractDraft control = new ContractDraft(Map.of("A", Map.of("const", "a\nb")), List.of(op("s", SCHEMA, true)));

        assertThat(List.of(number, text, bool, quote, slash, control).stream().map(ContractDigest::of).distinct()).hasSize(6);
    }

    @Test
    void ordersOfListsMatterAndEmptyResponsesAreAccepted() {
        ConnectorOperation one = new ConnectorOperation("a", "GET", "/a", null, null, null, null, null, Map.of());
        ConnectorOperation two = new ConnectorOperation("b", "GET", "/b", null, null, null, null, null, Map.of());

        assertThat(ContractDigest.of(new ContractDraft(Map.of(), List.of(one, two))))
                .isNotEqualTo(ContractDigest.of(new ContractDraft(Map.of(), List.of(two, one))));
    }
}
