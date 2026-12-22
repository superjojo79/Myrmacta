package be.myrmacta.infrastructure.security.oidc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import be.myrmacta.domain.user.port.in.RecordUserLoginUseCase;
import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.util.UriComponentsBuilder;

/** Connexion complète par code d'autorisation contre un fournisseur simulé (découverte, JWKS, jeton signé). */
@SpringBootTest(properties = {
    "spring.security.oauth2.client.registration.oidc.client-id=test-client",
    "spring.security.oauth2.client.registration.oidc.client-secret=test-secret"
})
@AutoConfigureMockMvc
abstract class AbstractOidcLoginTest {

    static final FakeOidcProvider PROVIDER = new FakeOidcProvider();

    @DynamicPropertySource
    static void issuer(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.client.provider.oidc.issuer-uri", PROVIDER::issuer);
    }

    @Autowired
    MockMvc mockMvc;

    @MockitoBean
    RecordUserLoginUseCase recordUserLogin;

    @Autowired
    OAuth2AuthorizedClientService authorizedClients;

    record Login(MockHttpSession session, MvcResult callback) {}

    Login logIn(Map<String, Object> idToken, Map<String, Object> userInfo) throws Exception {
        var claims = new HashMap<String, Object>(idToken);
        claims.putIfAbsent("sub", "pairwise-sub-1");
        var info = new HashMap<String, Object>(userInfo);
        info.putIfAbsent("sub", claims.get("sub"));
        PROVIDER.idTokenClaims = claims;
        PROVIDER.userInfoClaims = info;

        var session = new MockHttpSession();
        String redirect = mockMvc.perform(get("/oauth2/authorization/oidc").session(session))
                .andReturn().getResponse().getRedirectedUrl();
        var query = UriComponentsBuilder.fromUri(URI.create(redirect)).build().getQueryParams();
        PROVIDER.nonce = query.getFirst("nonce");
        String state = java.net.URLDecoder.decode(query.getFirst("state"), java.nio.charset.StandardCharsets.UTF_8);

        MvcResult callback = mockMvc.perform(get("/login/oauth2/code/oidc").session(session)
                        .param("code", "code").param("state", state))
                .andReturn();
        var after = (MockHttpSession) callback.getRequest().getSession(false);
        return new Login(after, callback);
    }

    int meStatus(Login login) throws Exception {
        var request = get("/api/auth/me");
        if (login.session() != null && !login.session().isInvalid()) {
            request.session(login.session());
        }
        return mockMvc.perform(request).andReturn().getResponse().getStatus();
    }

    String me(Login login) throws Exception {
        return mockMvc.perform(get("/api/auth/me").session(login.session())).andReturn().getResponse().getContentAsString();
    }

    /** Refus : 403, page lisible, aucune session utilisable, aucune inscription à l'annuaire. */
    void assertRefused(Login login) throws Exception {
        var response = login.callback().getResponse();
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentType()).startsWith("text/html");
        assertThat(response.getContentAsString()).contains("Accès refusé");
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
        assertThat(login.session() == null || login.session().isInvalid()).isTrue();
        assertThat(meStatus(login)).isEqualTo(401);
        verifyNoInteractions(recordUserLogin);
        // Les jetons d'un compte refusé ne restent pas en mémoire.
        assertThat((Object) authorizedClients.loadAuthorizedClient("oidc", "pairwise-sub-1")).isNull();
        assertThat(response.getContentAsString()).doesNotContain("pairwise-sub-1", "@");
    }
}
