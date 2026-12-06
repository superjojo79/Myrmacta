package be.myrmacta.domain.promotion.usecase;

import static org.assertj.core.api.Assertions.assertThat;

import be.myrmacta.domain.connector.port.out.ConnectorCatalog;
import be.myrmacta.domain.promotion.model.doc.ConfigDocs.ConnectorDoc;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** L'export ne contient jamais de secret : champs, valeurs imbriquées, identifiants d'URL. */
class ExportConfigurationSecretsTest {

    private static final ConnectorCatalog CATALOG = new ConnectorCatalog() {
        @Override
        public be.myrmacta.domain.connector.model.ConnectorDefinition get(String type) {
            throw new IllegalArgumentException(type);
        }

        @Override
        public List<be.myrmacta.domain.connector.model.ConnectorDefinition> listAll() {
            return List.of();
        }

        @Override
        public boolean isPasswordField(String type, String key) {
            return "http".equals(type) && key.equals("token");
        }
    };

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    @Test
    void isSecretPrendLesClesParNomEtLeCatalogue() {
        assertThat(ExportConfigurationUseCaseImpl.isSecret("http", "password", CATALOG)).isTrue();
        assertThat(ExportConfigurationUseCaseImpl.isSecret("http", "PASSWORD", CATALOG)).isTrue();
        assertThat(ExportConfigurationUseCaseImpl.isSecret("http", "clientSecret", CATALOG)).isTrue();
        assertThat(ExportConfigurationUseCaseImpl.isSecret("http", "dbPassword", CATALOG)).isTrue();
        assertThat(ExportConfigurationUseCaseImpl.isSecret("http", "token", CATALOG)).isTrue();
        assertThat(ExportConfigurationUseCaseImpl.isSecret("sftp", "token", CATALOG)).isFalse();
        assertThat(ExportConfigurationUseCaseImpl.isSecret("http", "url", CATALOG)).isFalse();
    }

    @Test
    void connectorDocRetireLesSecretsGardeLeursNomsEtTrieLaConfig() {
        Map<String, Object> config = map("url", "https://u:pw@host/x", "password", "p", "token", "t", "retry", 3,
                "nul", null, "headers", map("authorization", "a", "clientSecret", "s", "x", List.of("a", "b")));

        ConnectorDoc doc = ExportConfigurationUseCaseImpl.connectorDoc("Mon API", "http", true, config, CATALOG);

        assertThat(doc.name()).isEqualTo("Mon API");
        assertThat(doc.connectorType()).isEqualTo("http");
        assertThat(doc.enabled()).isTrue();
        assertThat(doc.secretFields()).containsExactly("password", "token");
        assertThat(doc.config()).containsOnlyKeys("url", "retry", "headers");
        assertThat(doc.config()).containsEntry("url", "https://host/x").containsEntry("retry", 3);
        assertThat(doc.config().get("headers"))
                .isEqualTo(map("authorization", "a", "x", List.of("a", "b")));
    }

    @Test
    void connectorDocDesactiveEstConserveTel() {
        assertThat(ExportConfigurationUseCaseImpl.connectorDoc("n", "http", false, Map.of(), CATALOG).enabled()).isFalse();
    }

    @Test
    void normalizeValueRetireNulsIdentifiantsEtSecretsImbriques() {
        Object out = ExportConfigurationUseCaseImpl.normalizeValue(
                map("a", null, "pwd", "x", "password", "y", "u", "ftp://bob:pw@h/p", "l", java.util.Arrays.asList("z", null,
                        map("clientSecret", "s", "k", "v"))));
        assertThat(out).isEqualTo(map("pwd", "x", "u", "ftp://h/p", "l", List.of("z", map("k", "v"))));
        assertThat(ExportConfigurationUseCaseImpl.normalizeValue(7)).isEqualTo(7);
        assertThat(ExportConfigurationUseCaseImpl.normalizeValue("texte")).isEqualTo("texte");
    }

    @Test
    void identifiantsDURLSeulementDansLAutorite() {
        for (String ok : new String[] {"git@host:repo.git", "https://host/p?email=a@b", "https://host/a@b",
                "https://host#x:y@z", "https://user@host/", "texte a:b@c"}) {
            assertThat(ExportConfigurationUseCaseImpl.normalizeValue(ok)).as(ok).isEqualTo(ok);
        }
        assertThat(ExportConfigurationUseCaseImpl.normalizeValue("https://bob:pw@host/x")).isEqualTo("https://host/x");
        assertThat(ExportConfigurationUseCaseImpl.normalizeValue("a+b.c-1://bob:pw@host/x")).isEqualTo("a+b.c-1://host/x");
    }

    @Test
    void carriesSecretDetecteSecretsNonVidesEtIdentifiantsDURL() {
        assertThat(ExportConfigurationUseCaseImpl.carriesSecret(map("password", "x"))).isTrue();
        assertThat(ExportConfigurationUseCaseImpl.carriesSecret(map("password", " "))).isFalse();
        assertThat(ExportConfigurationUseCaseImpl.carriesSecret(map("password", null))).isFalse();
        assertThat(ExportConfigurationUseCaseImpl.carriesSecret(map("a", map("clientSecret", "x")))).isTrue();
        assertThat(ExportConfigurationUseCaseImpl.carriesSecret(map("a", List.of("ok", map("password", "x"))))).isTrue();
        assertThat(ExportConfigurationUseCaseImpl.carriesSecret(List.of("https://u:p@h/"))).isTrue();
        assertThat(ExportConfigurationUseCaseImpl.carriesSecret("https://u:p@h/")).isTrue();
        assertThat(ExportConfigurationUseCaseImpl.carriesSecret("https://h/?e=a@b")).isFalse();
        assertThat(ExportConfigurationUseCaseImpl.carriesSecret(map("url", "https://h/", "n", 3))).isFalse();
        assertThat(ExportConfigurationUseCaseImpl.carriesSecret(List.of("a", "b"))).isFalse();
        assertThat(ExportConfigurationUseCaseImpl.carriesSecret(42)).isFalse();
    }

    @Test
    void connectorKeyEstUnSlugUnique() {
        Set<String> used = new HashSet<>();
        assertThat(ExportConfigurationUseCaseImpl.connectorKey("Mon API  Été!", used)).isEqualTo("mon-api-t");
        assertThat(ExportConfigurationUseCaseImpl.connectorKey("Mon API  Été!", used)).isEqualTo("mon-api-t-2");
        assertThat(ExportConfigurationUseCaseImpl.connectorKey("Mon API  Été!", used)).isEqualTo("mon-api-t-3");
        assertThat(ExportConfigurationUseCaseImpl.connectorKey("---", used)).isEqualTo("connector");
        assertThat(ExportConfigurationUseCaseImpl.connectorKey("---", used)).isEqualTo("connector-2");
        assertThat(ExportConfigurationUseCaseImpl.connectorKey("-a-", used)).isEqualTo("a");
        assertThat(ExportConfigurationUseCaseImpl.connectorKey("x".repeat(101), used)).isEqualTo("x".repeat(100));
        assertThat(ExportConfigurationUseCaseImpl.connectorKey("x".repeat(100), used)).isEqualTo("x".repeat(100) + "-2");
    }
}
