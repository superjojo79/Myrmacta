package be.myrmacta.infrastructure.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Issue #185 (§176, lot 2) — {@code scripts/provision-tenant.sh --entra} : configuration d'une instance connectée en direct
 * à Microsoft Entra ID, sans Keycloak ni machine-to-machine.
 */
class ProvisionTenantEntraScriptTest {

    private static final String DIRECTORY = "3f2504e0-4f89-41d3-9a0c-0305e82c3301";

    @TempDir
    Path dir;

    private static final String API = "aaaaaaaa-1111-2222-3333-444444444444";
    private static final String CLIENT = "bbbbbbbb-1111-2222-3333-444444444444";
    private static final String OTHER_CLIENT = "cccccccc-1111-2222-3333-444444444444";

    private record Run(int exit, String stderr) {}

    private Run provision(Map<String, String> environment, String... options) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(
                List.of("bash", Path.of("scripts", "provision-tenant.sh").toString(), "tenant_b"));
        command.addAll(List.of(options));
        ProcessBuilder builder = new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD);
        List.of("OIDC_ISSUER_URI", "OIDC_CLIENT_ID", "KEYCLOAK_URL", "KEYCLOAK_REALM", "PUBLIC_BASE_URL")
                .forEach(builder.environment()::remove);
        builder.environment().put("TENANT_DB_PASSWORD", "pw-de-test");
        builder.environment().putAll(environment);
        Process process = builder.start();
        String stderr = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        return new Run(process.waitFor(), stderr);
    }

    private Run entra(Map<String, String> environment, String directory) throws IOException, InterruptedException {
        return provision(environment, "--instance-dir", dir.toString(), "--port", "8082", "--entra", directory);
    }

    private List<String> settings() throws IOException {
        return Files.readAllLines(dir.resolve("tenant_b.env")).stream()
                .filter(line -> !line.startsWith("#") && !line.isBlank())
                .toList();
    }

    @Test
    void theInstanceReadsTheDirectoryAndTheAppRolesOfEntra() throws Exception {
        Run run = entra(Map.of("OIDC_CLIENT_ID", "client-entra"), DIRECTORY);

        assertThat(run.exit()).as(run.stderr()).isZero();
        assertThat(settings()).contains(
                "OIDC_ISSUER_URI=https://login.microsoftonline.com/" + DIRECTORY + "/v2.0",
                "OIDC_CLIENT_ID=client-entra",
                "OIDC_CLIENT_SECRET=",
                "APP_SECURITY_OIDC_TENANT_CLAIM=tid",
                "APP_SECURITY_OIDC_TENANT_CLAIM_VALUE=" + DIRECTORY,
                "APP_SECURITY_OIDC_ROLES_CLAIM=roles");
    }

    @Test
    void machineToMachineStaysOffAndNoKeycloakFileIsWritten() throws Exception {
        Run run = entra(Map.of(), DIRECTORY);

        assertThat(run.exit()).as(run.stderr()).isZero();
        assertThat(settings()).contains("OAUTH2_ISSUER_URI=", "M2M_TRUSTED_CLIENT_IDS=");
        assertThat(dir.resolve("tenant_b.keycloak.sh")).doesNotExist();
        assertThat(dir.resolve("tenant_b.realm.json")).doesNotExist();
        assertThat(dir.resolve("tenant_b.compose.env")).exists();
        assertThat(dir.resolve("tenant_b.apache.conf")).exists();
    }

    @Test
    void machineCallsAreConfiguredWhenTheApiAndItsClientsAreGiven() throws Exception {
        Run run = provision(Map.of(), "--instance-dir", dir.toString(), "--port", "8082", "--entra", DIRECTORY,
                "--entra-api", API.toUpperCase(), "--entra-client", CLIENT, "--entra-client", OTHER_CLIENT.toUpperCase());

        assertThat(run.exit()).as(run.stderr()).isZero();
        assertThat(settings()).contains(
                "OAUTH2_ISSUER_URI=https://login.microsoftonline.com/" + DIRECTORY + "/v2.0",
                "APP_SECURITY_M2M_AUDIENCE=" + API,
                "APP_SECURITY_M2M_TENANT_CLAIM=tid",
                "APP_SECURITY_M2M_TENANT_CLAIM_VALUE=" + DIRECTORY,
                "M2M_TRUSTED_CLIENT_IDS=" + CLIENT + "," + OTHER_CLIENT);
    }

    @Test
    void refusesHalfOrMalformedMachineSettings() throws Exception {
        for (List<String> options : List.of(
                List.of("--entra", DIRECTORY, "--entra-api", API),
                List.of("--entra", DIRECTORY, "--entra-client", CLIENT),
                List.of("--entra", DIRECTORY, "--entra-api", "api://myrmacta", "--entra-client", CLIENT),
                List.of("--entra", DIRECTORY, "--entra-api", API, "--entra-client", "a,b"),
                List.of("--entra-api", API, "--entra-client", CLIENT))) {
            List<String> command = new ArrayList<>(List.of("--instance-dir", dir.toString(), "--port", "8082"));
            command.addAll(options);
            assertThat(provision(Map.of(), command.toArray(String[]::new)).exit()).as(options.toString()).isNotZero();
        }
        assertThat(dir.resolve("tenant_b.env")).doesNotExist();
    }

    /** La claim {@code tid} d'Entra est en minuscules et la comparaison est exacte. */
    @Test
    void theDirectoryIdentifierIsWrittenInLowerCase() throws Exception {
        Run run = entra(Map.of(), DIRECTORY.toUpperCase());

        assertThat(run.exit()).as(run.stderr()).isZero();
        assertThat(settings()).contains("APP_SECURITY_OIDC_TENANT_CLAIM_VALUE=" + DIRECTORY);
    }

    /** Entra compare les URI au caractère près : le script donne les deux à déclarer. */
    @Test
    void theTwoRedirectUrisToDeclareAreGiven() throws Exception {
        Run run = entra(Map.of("PUBLIC_BASE_URL", "https://myrmacta.example.be/"), DIRECTORY);

        assertThat(run.exit()).as(run.stderr()).isZero();
        assertThat(run.stderr()).contains(
                "https://myrmacta.example.be/tenant_b/login/oauth2/code/oidc\n",
                "https://myrmacta.example.be/tenant_b/\n");
    }

    @Test
    void refusesADirectoryThatIsNotAnIdentifier() throws Exception {
        for (String directory : List.of("common", "organizations", "contoso.onmicrosoft.com", DIRECTORY + "0",
                DIRECTORY.substring(1), "")) {
            assertThat(entra(Map.of(), directory).exit()).as(directory).isNotZero();
        }
        assertThat(dir.resolve("tenant_b.env")).doesNotExist();
    }

    @Test
    void refusesContradictoryOrIncompleteOptions() throws Exception {
        assertThat(provision(Map.of(), "--entra", DIRECTORY).exit()).as("sans --instance-dir").isNotZero();
        assertThat(provision(Map.of("KEYCLOAK_URL", "https://auth.example.be", "PUBLIC_BASE_URL",
                "https://myrmacta.example.be"), "--instance-dir", dir.toString(), "--port", "8082", "--entra", DIRECTORY,
                "--realm-per-tenant").exit()).as("avec un realm Keycloak").isNotZero();
        assertThat(entra(Map.of("OIDC_ISSUER_URI", "https://auth.example.be/realms/myrmacta"), DIRECTORY).exit())
                .as("émetteur d'un autre fournisseur dans l'environnement").isNotZero();
        assertThat(dir.resolve("tenant_b.env")).doesNotExist();
    }
}
