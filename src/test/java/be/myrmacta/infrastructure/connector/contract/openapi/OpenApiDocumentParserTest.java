package be.myrmacta.infrastructure.connector.contract.openapi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.connector.model.ConnectorValidationException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Bornes du lecteur JSON/YAML (D-CONTRACT-OPENAPI-SAFE-PARSE). La taille, la profondeur et les alias sont acceptés
 * pile à la limite et refusés juste au-dessus ; un document hostile ne sort jamais du parseur.
 */
class OpenApiDocumentParserTest {

    private static final String OBJECT = "openapi: the document must be an object with string keys";
    private static final String UNREADABLE_YAML = "openapi: unreadable document (YAMLException)";

    private static String tooLarge(int maxBytes) {
        return "openapi: le document dépasse la limite de " + maxBytes + " octets";
    }

    private static Map<String, Object> parse(String text, int maxBytes) {
        return OpenApiDocumentParser.parse(text.getBytes(StandardCharsets.UTF_8), maxBytes);
    }

    private static void refused(String text, int maxBytes, String message) {
        assertThatThrownBy(() -> parse(text, maxBytes))
                .isInstanceOf(ConnectorValidationException.class)
                .hasMessage(message);
    }

    @Test
    void acceptsADocumentOfExactlyMaxBytesAndRefusesOneMoreForYamlAndJson() {
        assertThat(parse(yamlOfSize(10), 10)).containsEntry("k", "aaaaaaa");
        assertThat(parse(yamlOfSize(11), 11)).containsKey("k");
        refused(yamlOfSize(11), 10, tooLarge(10));

        assertThat(parse(jsonOfSize(10), 10)).containsEntry("k", "aa");
        assertThat(parse(jsonOfSize(11), 11)).containsKey("k");
        refused(jsonOfSize(11), 10, tooLarge(10));
    }

    @Test
    void countsBytesNotCodePoints() {
        String yaml = "k: €€";
        byte[] bytes = yaml.getBytes(StandardCharsets.UTF_8);
        assertThat(bytes.length).isGreaterThan(yaml.codePointCount(0, yaml.length()));
        assertThat(parse(yaml, bytes.length)).containsKey("k");
        refused(yaml, bytes.length - 1, tooLarge(bytes.length - 1));
    }

    @Test
    void acceptsYamlNestingAtTheLimitAndRefusesOneMoreLevel() {
        // La clé racine compte pour un niveau : 63 maps imbriquées atteignent la limite de 64, 64 la dépassent.
        assertThat(parse(nested(63), 100_000)).containsKey("v");
        refused(nested(64), 100_000, UNREADABLE_YAML);
    }

    @Test
    void acceptsJsonNestingAtTheLimitAndRefusesOneMoreLevel() {
        // L'objet racine compte pour un niveau, comme la racine YAML : 64 objets imbriqués passent, 65 non.
        assertThat(parse(jsonNested(64), 100_000)).containsKey("a");
        refused(jsonNested(65), 100_000, "openapi: unreadable document (StreamConstraintsException)");
    }

    @Test
    void acceptsTwentyCollectionAliasesAndRefusesTwentyOne() {
        assertThat(parse(aliases(20), 100_000)).containsKeys("a", "b");
        refused(aliases(21), 100_000, UNREADABLE_YAML);
    }

    @Test
    void refusesRecursiveKeysDuplicateKeysAndNonStringKeys() {
        refused("&a {a: *a}: value\n", 100_000, UNREADABLE_YAML);
        refused("openapi: \"3.0.0\"\nopenapi: \"3.1.0\"\n", 100_000, "openapi: unreadable document (DuplicateKeyException)");
        refused("1: a\nb: c\n", 100_000, OBJECT);
    }

    @Test
    void refusesWhatIsNotAnObjectAndKeepsDatesAsText() {
        refused("", 100, OBJECT);
        refused("   \n", 100, OBJECT);
        refused("null\n", 100, OBJECT);
        refused("[]\n", 100, OBJECT);
        refused("42\n", 100, OBJECT);
        assertThat(parse("a: 2020-01-02\n", 100)).containsEntry("a", "2020-01-02");
    }

    @Test
    void refusesMalformedUtf8WithTheExactMessage() {
        assertThatThrownBy(() -> OpenApiDocumentParser.parse(new byte[] {(byte) 0xff, (byte) 0xfe}, 100))
                .isInstanceOf(ConnectorValidationException.class)
                .hasMessage("openapi: the document must be UTF-8");
    }

    @Test
    void readsJsonAfterWhitespaceAndRefusesWhatOnlyTheJsonParserRejects() {
        assertThat(parse(" {\"a\":1}", 100)).containsEntry("a", 1);
        // Un zéro en tête est illégal en JSON et accepté par YAML : le refus prouve que « { » choisit Jackson,
        // y compris après un blanc ou un BOM (le BOM restant fait échouer Jackson, pas le chemin YAML).
        refused(" {\"a\":01}", 100, "openapi: unreadable document (StreamReadException)");
        refused(" \uFEFF{\"a\":1}", 100, "openapi: unreadable document (StreamReadException)");
        refused("{\"a\":1,\"a\":2}", 100, "openapi: unreadable document (StreamReadException)");
    }

    /** « k: » fait 3 points de code ; le reste est la valeur, pour tomber pile sur {@code codePoints}. */
    private static String yamlOfSize(int bytes) {
        String prefix = "k: ";
        return prefix + "a".repeat(bytes - prefix.length());
    }

    /** {@code {"k":""}} fait 8 octets ; le reste est le texte de la valeur. */
    private static String jsonOfSize(int bytes) {
        String prefix = "{\"k\":\"";
        String suffix = "\"}";
        return prefix + "a".repeat(bytes - prefix.length() - suffix.length()) + suffix;
    }

    private static String jsonNested(int levels) {
        return "{\"a\":".repeat(levels - 1) + "{\"a\":1}" + "}".repeat(levels - 1);
    }

    private static String nested(int flowLevels) {
        StringBuilder yaml = new StringBuilder("v: ");
        for (int i = 0; i < flowLevels; i++) {
            yaml.append("{a: ");
        }
        yaml.append('1');
        for (int i = 0; i < flowLevels; i++) {
            yaml.append('}');
        }
        return yaml.toString();
    }

    private static String aliases(int count) {
        StringBuilder yaml = new StringBuilder("a: &a [1, 2]\nb: [");
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                yaml.append(", ");
            }
            yaml.append("*a");
        }
        yaml.append("]\n");
        return yaml.toString();
    }
}
