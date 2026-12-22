package be.myrmacta.infrastructure.security.oidc;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/** Fournisseur OIDC de test sur la boucle locale : découverte, JWKS, jeton signé et UserInfo, réglés par le test. */
final class FakeOidcProvider {

    private static final JsonMapper JSON = JsonMapper.shared();

    private final HttpServer server;
    private final RSAKey key;

    volatile Map<String, Object> idTokenClaims = Map.of();
    volatile Map<String, Object> userInfoClaims = Map.of();
    volatile String nonce;

    FakeOidcProvider() {
        try {
            key = new RSAKeyGenerator(2048).keyID("test").generate();
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        route("/.well-known/openid-configuration", () -> Map.of(
                "issuer", issuer(),
                "authorization_endpoint", issuer() + "/authorize",
                "token_endpoint", issuer() + "/token",
                "userinfo_endpoint", issuer() + "/userinfo",
                "jwks_uri", issuer() + "/jwks",
                "response_types_supported", new String[] {"code"},
                "subject_types_supported", new String[] {"pairwise"},
                "id_token_signing_alg_values_supported", new String[] {"RS256"}));
        route("/jwks", () -> new JWKSet(key.toPublicJWK()).toJSONObject());
        route("/token", () -> Map.of(
                "access_token", "access", "token_type", "Bearer", "expires_in", 300, "scope", "openid profile email",
                "id_token", idToken()));
        route("/userinfo", () -> userInfoClaims);
        server.start();
    }

    String issuer() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private void route(String path, java.util.function.Supplier<Object> body) {
        server.createContext(path, exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] json = JSON.writeValueAsString(body.get()).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, json.length);
            try (var out = exchange.getResponseBody()) {
                out.write(json);
            }
        });
    }

    /** Jeton d'accès signé avec la clé publiée : les claims du test s'ajoutent à l'émetteur et à la durée de vie. */
    String accessToken(Map<String, Object> claims) {
        var set = new JWTClaimsSet.Builder()
                .issuer(issuer())
                .issueTime(Date.from(Instant.now()))
                .expirationTime(Date.from(Instant.now().plusSeconds(300)));
        claims.forEach(set::claim);
        return sign(set.build());
    }

    private String idToken() {
        var claims = new JWTClaimsSet.Builder()
                .issuer(issuer())
                .audience("test-client")
                .issueTime(Date.from(Instant.now()))
                .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                .claim("nonce", nonce);
        idTokenClaims.forEach(claims::claim);
        return sign(claims.build());
    }

    private String sign(JWTClaimsSet claims) {
        try {
            var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test").build(), claims);
            jwt.sign(new RSASSASigner(key));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }
}
