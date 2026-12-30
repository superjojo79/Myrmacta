package be.myrmacta.infrastructure.overlay;

import static be.myrmacta.infrastructure.overlay.OverlayTestSupport.newKey;
import static be.myrmacta.infrastructure.overlay.OverlayTestSupport.probeWasm;
import static be.myrmacta.infrastructure.overlay.OverlayTestSupport.sha256;
import static be.myrmacta.infrastructure.overlay.OverlayTestSupport.sign;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.overlay.model.OverlayFailure;
import be.myrmacta.domain.overlay.model.OverlayLimits;
import be.myrmacta.domain.overlay.model.OverlayManifest;
import be.myrmacta.domain.overlay.model.OverlayResult;
import be.myrmacta.infrastructure.overlay.OverlayPackageVerifier.Rejection;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * TODO §197 (D-OVERLAY-V1, D-OVERLAY-HOST-API) — contrat de l'API hôte v1, FIGÉ (registre §197) : tout changement qui rompt l'une de ces
 * garanties casse des overlays installés chez un opérateur. Les ajouts restent permis (champ de manifeste facultatif,
 * code d'échec nouveau) ; une v2 future devra continuer d'accepter les manifestes {@code apiVersion: 1}. Ce test échoue
 * si v1 change : il épingle la version, le préfixe de domaine de la signature, l'ABI de l'invité (import {@code env.put},
 * exports, codage du résultat), les codes d'échec et leurs messages fixes, les plafonds par défaut et le maximum absolu.
 * Ne sont pas garantis : les performances, les plafonds fixés par l'opérateur ({@code ceiling-*}).
 * <p>Les noms exacts des champs JSON du manifeste ({@code id, version, apiVersion, signer, wasmSha256, description,
 * limits}) et du bloc {@code limits} ({@code memoryPages, timeoutMillis, maxInputBytes, maxDeposits, maxDepositBytes,
 * maxResultBytes}, les six obligatoires) sont figés : un ajout n'est compatible que pour les paquets existants — un
 * paquet qui utilise un champ nouveau exige une instance qui le connaît, une instance plus ancienne le refuse.
 */
class OverlayHostApiV1ContractTest {

    @Test
    void theHostApiVersionIsOneAndOnlyOneIsAccepted() {
        assertThat(OverlayManifest.HOST_API_VERSION).isEqualTo(1);
        // une v2 future devra accepter les manifestes v1 : l'égalité stricte d'aujourd'hui est le comportement des instances v1
        assertThatThrownBy(() -> manifest(0)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("apiVersion");
        assertThatThrownBy(() -> manifest(2)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("apiVersion");
    }

    @Test
    void theSignatureDomainSeparationPrefixIsFrozen() {
        // les outils de signature signent exactement ce préfixe suivi du manifeste (voir scripts/overlay-sign.sh)
        assertThat(new String(OverlayPackageVerifier.signedMessage("{}".getBytes(StandardCharsets.UTF_8)), StandardCharsets.ISO_8859_1))
                .startsWith("myrmacta-overlay-v1\0")
                .endsWith("{}");
    }

    @Test
    void theGuestContractIsFrozen() {
        // le probe compile l'ABI v1 : exports memory, alloc(i32)->i32, dealloc(i32,i32), process(i32,i32)->i64 ;
        // seul import env.put(nom_ptr, nom_len, données_ptr, données_len)->i32 ; résultat (adresse << 32) | longueur
        OverlayLimits limits = new OverlayLimits(64, 10_000, 1_000, 10, 100_000, 65_536);
        VerifiedOverlay probe = new VerifiedOverlay(
                new OverlayManifest("probe", "1.0.0", 1, "acme", sha256(probeWasm()), "", limits), probeWasm());
        try (ChicoryOverlayRuntime rt = new ChicoryOverlayRuntime(1)) {
            rt.load(probe);
            OverlayResult r = rt.invoke("probe", "Ehello".getBytes(StandardCharsets.UTF_8));
            assertThat(new String(r.result(), StandardCharsets.UTF_8)).isEqualTo("{\"ok\":true}");
            assertThat(r.deposits()).hasSize(1);
            assertThat(r.deposits().get(0).name()).isEqualTo("out/echo.txt");
            assertThat(new String(r.deposits().get(0).content(), StandardCharsets.UTF_8)).isEqualTo("hello");
            assertThatThrownBy(() -> rt.invoke("absent", "x".getBytes(StandardCharsets.UTF_8)))
                    .isInstanceOf(OverlayFailure.class)
                    .satisfies(e -> assertThat(((OverlayFailure) e).code()).isEqualTo(OverlayFailure.Code.NOT_LOADED));
        }
    }

    @Test
    void theFailureCodesAndTheirFixedMessagesAreFrozen() {
        List<String> messages = Arrays.stream(OverlayFailure.Code.values()).map(c -> new OverlayFailure(c).getMessage()).toList();
        // huit codes, messages fixes, jamais d'entrée, de sortie ni de message de l'overlay
        assertThat(messages).containsExactly(
                "overlay not loaded",
                "too many overlay calls in progress",
                "overlay input exceeds the limit",
                "overlay call exceeded its time limit",
                "overlay call exceeded its memory limit",
                "overlay call aborted",
                "overlay deposit refused",
                "overlay result is missing or exceeds the limit");
    }

    @Test
    void theDefaultLimitsAndTheHardMaximumAreFrozen() {
        assertThat(OverlayLimits.DEFAULTS).isEqualTo(new OverlayLimits(1_024, 10_000L, 16 * 1024 * 1024, 200, 64L * 1024 * 1024, 64 * 1024));
        assertThat(OverlayLimits.HARD_MAXIMUM)
                .isEqualTo(new OverlayLimits(8_192, 120_000L, 128 * 1024 * 1024, 1_000, 256L * 1024 * 1024, 1024 * 1024));
        // plancher du délai : en dessous, un appel expire avant d'avoir démarré
        assertThat(OverlayLimits.MIN_TIMEOUT_MILLIS).isEqualTo(50L);
    }

    @Test
    void theManifestJsonFieldNamesAreFrozen() {
        // manifeste complet, littéral : ces noms de champs sont le contrat v1, acceptés tels quels par OverlayPackageVerifier
        String json = """
                {
                  "id": "probe",
                  "version": "1.2.3",
                  "apiVersion": 1,
                  "signer": "acme",
                  "wasmSha256": "%s",
                  "description": "contrat v1",
                  "limits": {
                    "memoryPages": 64,
                    "timeoutMillis": 500,
                    "maxInputBytes": 1000,
                    "maxDeposits": 2,
                    "maxDepositBytes": 2000,
                    "maxResultBytes": 300
                  }
                }""".formatted(sha256(probeWasm()));
        KeyPair acme = newKey();
        OverlayPackageVerifier verifier = new OverlayPackageVerifier(
                Map.of("acme", acme.getPublic()), Set.of(), Set.of(), OverlayLimits.DEFAULTS, 8 * 1024 * 1024);
        byte[] manifest = json.getBytes(StandardCharsets.UTF_8);
        VerifiedOverlay verified = verifier.verify(new OverlayPackage(manifest, probeWasm(), sign(acme, manifest)));
        assertThat(verified.manifest().id()).isEqualTo("probe");
        assertThat(verified.manifest().version()).isEqualTo("1.2.3");
        assertThat(verified.manifest().signer()).isEqualTo("acme");
        assertThat(verified.manifest().description()).isEqualTo("contrat v1");
        assertThat(verified.manifest().limits()).isEqualTo(new OverlayLimits(64, 500, 1000, 2, 2000, 300));
        // champ inconnu ou renommé, bloc limits incomplet ou avec un champ de trop : une instance v1 refuse (MANIFEST_INVALID)
        for (String broken : new String[] {
                json.replace("\"apiVersion\": 1,", "\"apiVersion\": 1, \"source\": \"x\","),
                json.replace("\"maxInputBytes\"", "\"inputBytes\""),
                json.replace("\"maxDeposits\": 2,", ""),
                json.replace("\"maxDeposits\": 2,", "\"maxDeposits\": 2, \"threads\": 1,"),
        }) {
            byte[] tampered = broken.getBytes(StandardCharsets.UTF_8);
            assertThatThrownBy(() -> verifier.verify(new OverlayPackage(tampered, probeWasm(), sign(acme, tampered))))
                    .isInstanceOf(Rejection.class)
                    .satisfies(e -> assertThat(((Rejection) e).code()).isEqualTo(Rejection.Code.MANIFEST_INVALID));
        }
    }

    private static OverlayManifest manifest(int apiVersion) {
        return new OverlayManifest("probe", "1.0.0", apiVersion, "acme", sha256(probeWasm()), "", OverlayLimits.DEFAULTS);
    }
}
