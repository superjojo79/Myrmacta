package be.myrmacta.infrastructure.overlay;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.util.HexFormat;

/** Outils de test des overlays : clés Ed25519, signature, empreinte et binaire d'essai {@code probe.wasm}. */
final class OverlayTestSupport {

    private OverlayTestSupport() {}

    static KeyPair newKey() {
        try {
            return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Signe un manifeste comme le fait l'outillage : préfixe de domaine puis manifeste. */
    static byte[] sign(KeyPair key, byte[] manifest) {
        return signRaw(key, OverlayPackageVerifier.signedMessage(manifest));
    }

    static byte[] signRaw(KeyPair key, byte[] message) {
        try {
            Signature s = Signature.getInstance("Ed25519");
            s.initSign(key.getPrivate());
            s.update(message);
            return s.sign();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] probeWasm() {
        try (InputStream in = OverlayTestSupport.class.getResourceAsStream("/overlay/probe.wasm")) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] manifest(String id, String signer, String wasmSha256) {
        return manifest(id, signer, wasmSha256, "");
    }

    static byte[] manifest(String id, String signer, String wasmSha256, String extraJson) {
        return ("{\"id\":\"" + id + "\",\"version\":\"1.0.0\",\"apiVersion\":1,\"signer\":\"" + signer + "\",\"wasmSha256\":\""
                + wasmSha256 + "\"" + extraJson + "}").getBytes(StandardCharsets.UTF_8);
    }
}
