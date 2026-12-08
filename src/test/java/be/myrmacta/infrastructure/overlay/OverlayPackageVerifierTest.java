package be.myrmacta.infrastructure.overlay;

import static be.myrmacta.infrastructure.overlay.OverlayTestSupport.manifest;
import static be.myrmacta.infrastructure.overlay.OverlayTestSupport.newKey;
import static be.myrmacta.infrastructure.overlay.OverlayTestSupport.probeWasm;
import static be.myrmacta.infrastructure.overlay.OverlayTestSupport.sha256;
import static be.myrmacta.infrastructure.overlay.OverlayTestSupport.sign;
import static be.myrmacta.infrastructure.overlay.OverlayTestSupport.signRaw;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.overlay.model.OverlayLimits;
import be.myrmacta.infrastructure.overlay.OverlayPackageVerifier.Rejection;
import java.security.KeyPair;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** TODO §163 (D-OVERLAY-TRUST) — un paquet n'est installé que signé par une clé de confiance non révoquée. */
class OverlayPackageVerifierTest {

    private final KeyPair acme = newKey();
    private final KeyPair other = newKey();
    private final byte[] wasm = probeWasm();

    private OverlayPackageVerifier verifier(Set<String> revokedKeys, Set<String> revokedHashes) {
        return new OverlayPackageVerifier(
                Map.of("acme", acme.getPublic(), "other", other.getPublic()), revokedKeys, revokedHashes, OverlayLimits.DEFAULTS, 1024 * 1024);
    }

    private OverlayPackageVerifier verifier() {
        return verifier(Set.of(), Set.of());
    }

    private OverlayPackage signed(KeyPair key, byte[] manifestBytes, byte[] module) {
        return new OverlayPackage(manifestBytes, module, sign(key, manifestBytes));
    }

    @Test
    void acceptsAValidSignedPackage() {
        byte[] m = manifest("probe", "acme", sha256(wasm), ",\"description\":\"essai\"");
        VerifiedOverlay v = verifier().verify(signed(acme, m, wasm));
        assertThat(v.manifest().id()).isEqualTo("probe");
        assertThat(v.manifest().signer()).isEqualTo("acme");
        assertThat(v.manifest().description()).isEqualTo("essai");
        assertThat(v.manifest().limits()).isEqualTo(OverlayLimits.DEFAULTS);
        assertThat(v.wasm()).isEqualTo(wasm);
    }

    @Test
    void readsExplicitLimits() {
        byte[] m = manifest("probe", "acme", sha256(wasm),
                ",\"limits\":{\"memoryPages\":64,\"timeoutMillis\":500,\"maxInputBytes\":1000,\"maxDeposits\":2,\"maxDepositBytes\":2000,\"maxResultBytes\":300}");
        assertThat(verifier().verify(signed(acme, m, wasm)).manifest().limits())
                .isEqualTo(new OverlayLimits(64, 500, 1000, 2, 2000, 300));
    }

    @Test
    void refusesATamperedManifest() {
        byte[] m = manifest("probe", "acme", sha256(wasm));
        OverlayPackage p = signed(acme, m, wasm);
        byte[] tampered = manifest("probe2", "acme", sha256(wasm));
        assertRejected(new OverlayPackage(tampered, wasm, p.signature()), Rejection.Code.SIGNATURE_INVALID);
    }

    @Test
    void refusesATamperedModule() {
        byte[] m = manifest("probe", "acme", sha256(wasm));
        byte[] other = wasm.clone();
        other[other.length - 1] ^= 1;
        assertRejected(new OverlayPackage(m, other, sign(acme, m)), Rejection.Code.HASH_MISMATCH);
    }

    @Test
    void refusesAKeyOutsideTheTrustStore() {
        byte[] m = manifest("probe", "acme", sha256(wasm));
        assertRejected(signed(newKey(), m, wasm), Rejection.Code.SIGNATURE_INVALID);
    }

    @Test
    void refusesAManifestThatNamesAnotherSignerThanTheKeyThatSigned() {
        byte[] m = manifest("probe", "other", sha256(wasm));
        assertRejected(signed(acme, m, wasm), Rejection.Code.SIGNER_MISMATCH);
    }

    @Test
    void refusesARevokedKeyEvenWithAValidSignature() {
        byte[] m = manifest("probe", "acme", sha256(wasm));
        assertRejected(verifier(Set.of("acme"), Set.of()), signed(acme, m, wasm), Rejection.Code.KEY_REVOKED);
    }

    @Test
    void refusesARevokedModuleHash() {
        byte[] m = manifest("probe", "acme", sha256(wasm));
        assertRejected(verifier(Set.of(), Set.of(sha256(wasm))), signed(acme, m, wasm), Rejection.Code.HASH_REVOKED);
    }

    @Test
    void refusesLimitsAboveTheOperatorCeiling() {
        byte[] m = manifest("probe", "acme", sha256(wasm),
                ",\"limits\":{\"memoryPages\":1025,\"timeoutMillis\":500,\"maxInputBytes\":1000,\"maxDeposits\":2,\"maxDepositBytes\":2000,\"maxResultBytes\":300}");
        assertRejected(signed(acme, m, wasm), Rejection.Code.LIMITS_ABOVE_CEILING);
    }

    @Test
    void acceptsLimitsAtTheCeiling() {
        byte[] m = manifest("probe", "acme", sha256(wasm),
                ",\"limits\":{\"memoryPages\":1024,\"timeoutMillis\":10000,\"maxInputBytes\":16777216,\"maxDeposits\":200,\"maxDepositBytes\":67108864,\"maxResultBytes\":65536}");
        assertThat(verifier().verify(signed(acme, m, wasm)).manifest().limits()).isEqualTo(OverlayLimits.DEFAULTS);
    }

    @Test
    void refusesMalformedManifestsOnceSigned() {
        for (String json : new String[] {
            "not json",
            "{}",
            "{\"id\":\"probe\"}",
            "{\"id\":\"Probe\",\"version\":\"1.0.0\",\"apiVersion\":1,\"signer\":\"acme\",\"wasmSha256\":\"" + sha256(wasm) + "\"}",
            "{\"id\":\"probe\",\"id\":\"probe\",\"version\":\"1.0.0\",\"apiVersion\":1,\"signer\":\"acme\",\"wasmSha256\":\"" + sha256(wasm) + "\"}",
            "{\"id\":\"probe\",\"version\":\"1.0.0\",\"apiVersion\":1,\"signer\":\"acme\",\"wasmSha256\":\"" + sha256(wasm) + "\",\"extra\":1}",
            "{\"id\":\"probe\",\"version\":\"1.0.0\",\"apiVersion\":2,\"signer\":\"acme\",\"wasmSha256\":\"" + sha256(wasm) + "\"}",
        }) {
            byte[] m = json.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            assertRejected(signed(acme, m, wasm), Rejection.Code.MANIFEST_INVALID);
        }
    }

    @Test
    void boundsTheSizeOfTheModuleAndOfTheManifest() {
        OverlayPackageVerifier small = new OverlayPackageVerifier(
                Map.of("acme", acme.getPublic()), Set.of(), Set.of(), OverlayLimits.DEFAULTS, wasm.length);
        byte[] m = manifest("probe", "acme", sha256(wasm));
        assertThat(small.verify(signed(acme, m, wasm)).wasm()).hasSize(wasm.length);
        byte[] bigger = java.util.Arrays.copyOf(wasm, wasm.length + 1);
        byte[] m2 = manifest("probe", "acme", sha256(bigger));
        assertRejected(small, signed(acme, m2, bigger), Rejection.Code.MODULE_TOO_LARGE);

        byte[] hugeManifest = manifest("probe", "acme", sha256(wasm), ",\"description\":\"" + "d".repeat(OverlayPackageVerifier.MAX_MANIFEST_BYTES) + "\"");
        assertRejected(signed(acme, hugeManifest, wasm), Rejection.Code.MANIFEST_INVALID);
    }

    @Test
    void refusesAMissingOrMalformedSignature() {
        byte[] m = manifest("probe", "acme", sha256(wasm));
        assertRejected(new OverlayPackage(m, wasm, new byte[0]), Rejection.Code.SIGNATURE_INVALID);
        assertRejected(new OverlayPackage(m, wasm, new byte[63]), Rejection.Code.SIGNATURE_INVALID);
        assertRejected(new OverlayPackage(m, wasm, new byte[64]), Rejection.Code.SIGNATURE_INVALID);
    }

    @Test
    void rejectionMessagesNeverCarryPackageContent() {
        byte[] m = "secret-data-in-manifest".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        assertThatThrownBy(() -> verifier().verify(new OverlayPackage(m, wasm, sign(acme, m))))
                .isInstanceOf(Rejection.class)
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain("secret"));
    }

    private void assertRejected(OverlayPackage p, Rejection.Code code) {
        assertRejected(verifier(), p, code);
    }

    private void assertRejected(OverlayPackageVerifier v, OverlayPackage p, Rejection.Code code) {
        assertThatThrownBy(() -> v.verify(p)).isInstanceOf(Rejection.class).satisfies(e -> assertThat(((Rejection) e).code()).isEqualTo(code));
    }

    @Test
    void refusesASignatureMadeWithoutTheDomainPrefix() {
        byte[] m = manifest("probe", "acme", sha256(wasm));
        assertRejected(new OverlayPackage(m, wasm, signRaw(acme, m)), Rejection.Code.SIGNATURE_INVALID);
    }

    @Test
    void anUnsignedMalformedManifestIsRefusedAsASignatureFailureBeforeBeingParsed() {
        byte[] m = "not json at all".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        assertRejected(new OverlayPackage(m, wasm, new byte[64]), Rejection.Code.SIGNATURE_INVALID);
        assertRejected(new OverlayPackage(m, wasm, sign(newKey(), m)), Rejection.Code.SIGNATURE_INVALID);
    }

    @Test
    void acceptsASignatureFromAnyTrustedKeyAndPinsTheSignerToIt() {
        byte[] m = manifest("probe", "other", sha256(wasm));
        assertThat(verifier().verify(signed(other, m, wasm)).manifest().signer()).isEqualTo("other");
    }

    @Test
    void refusesTheSamePublicKeyUnderTwoIdentifiers() {
        assertThatThrownBy(() -> new OverlayPackageVerifier(
                Map.of("a", acme.getPublic(), "b", acme.getPublic()), Set.of(), Set.of(), OverlayLimits.DEFAULTS, 1024))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aRevokedKeyIsNeverUsedEvenWhenAnotherTrustedKeyExists() {
        byte[] m = manifest("probe", "acme", sha256(wasm));
        assertRejected(verifier(Set.of("acme"), Set.of()), signed(acme, m, wasm), Rejection.Code.KEY_REVOKED);
        byte[] m2 = manifest("probe", "other", sha256(wasm));
        assertThat(verifier(Set.of("acme"), Set.of()).verify(signed(other, m2, wasm)).manifest().signer()).isEqualTo("other");
    }

    @Test
    void refusesEachLimitAboveTheCeilingOnItsOwn() {
        String[] fields = {"memoryPages", "timeoutMillis", "maxInputBytes", "maxDeposits", "maxDepositBytes", "maxResultBytes"};
        long[] atCeiling = {1_024, 10_000, 16_777_216, 200, 67_108_864, 65_536};
        for (int over = 0; over < fields.length; over++) {
            StringBuilder limits = new StringBuilder(",\"limits\":{");
            for (int i = 0; i < fields.length; i++) {
                limits.append(i == 0 ? "" : ",").append('"').append(fields[i]).append("\":").append(atCeiling[i] + (i == over ? 1 : 0));
            }
            byte[] m = manifest("probe", "acme", sha256(wasm), limits.append('}').toString());
            assertRejected(signed(acme, m, wasm), Rejection.Code.LIMITS_ABOVE_CEILING);
        }
    }

    @Test
    void refusesPartialOrMistypedLimitsAndMistypedFields() {
        String sha = sha256(wasm);
        for (String extra : new String[] {
            ",\"limits\":{\"memoryPages\":64}",
            ",\"limits\":[]",
            ",\"limits\":{\"memoryPages\":\"64\",\"timeoutMillis\":500,\"maxInputBytes\":1000,\"maxDeposits\":2,\"maxDepositBytes\":2000,\"maxResultBytes\":300}",
            ",\"limits\":{\"memoryPages\":64.5,\"timeoutMillis\":500,\"maxInputBytes\":1000,\"maxDeposits\":2,\"maxDepositBytes\":2000,\"maxResultBytes\":300}",
            ",\"limits\":{\"memoryPages\":0,\"timeoutMillis\":500,\"maxInputBytes\":1000,\"maxDeposits\":2,\"maxDepositBytes\":2000,\"maxResultBytes\":300}",
            ",\"limits\":{\"memoryPages\":64,\"timeoutMillis\":500,\"maxInputBytes\":1000,\"maxDeposits\":2,\"maxDepositBytes\":2000,\"maxResultBytes\":300,\"extra\":1}",
            ",\"description\":5",
        }) {
            assertRejected(signed(acme, manifest("probe", "acme", sha, extra), wasm), Rejection.Code.MANIFEST_INVALID);
        }
    }

    @Test
    void boundsTheManifestSizeAtNAndNPlusOne() {
        byte[] base = manifest("probe", "acme", sha256(wasm));
        byte[] atMax = java.util.Arrays.copyOf(base, OverlayPackageVerifier.MAX_MANIFEST_BYTES);
        java.util.Arrays.fill(atMax, base.length, atMax.length, (byte) ' ');
        assertThat(verifier().verify(signed(acme, atMax, wasm)).manifest().id()).isEqualTo("probe");
        byte[] over = java.util.Arrays.copyOf(base, OverlayPackageVerifier.MAX_MANIFEST_BYTES + 1);
        java.util.Arrays.fill(over, base.length, over.length, (byte) ' ');
        assertRejected(signed(acme, over, wasm), Rejection.Code.MANIFEST_INVALID);
    }

    @Test
    void refusesASignatureOfTheWrongLength() {
        byte[] m = manifest("probe", "acme", sha256(wasm));
        assertRejected(new OverlayPackage(m, wasm, new byte[65]), Rejection.Code.SIGNATURE_INVALID);
    }
}
