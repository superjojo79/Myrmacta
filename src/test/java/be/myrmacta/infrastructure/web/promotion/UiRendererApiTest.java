package be.myrmacta.infrastructure.web.promotion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import be.myrmacta.support.OidcClientTestConfiguration;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** Renderer du portail : fichiers fournis à l'exploitation, servis sous la chaîne BFF réelle. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(OidcClientTestConfiguration.class)
class UiRendererApiTest {

    private static final Path DIR = tempDir();

    @DynamicPropertySource
    static void renderer(DynamicPropertyRegistry registry) {
        registry.add("app.ui.renderer.dir", DIR::toString);
    }

    private static Path tempDir() {
        try {
            Path dir = Files.createTempDirectory("renderer");
            Files.writeString(dir.resolve("renderer.js"), "export const r = 1;");
            Files.writeString(dir.resolve("renderer.css"), "body{margin:0}");
            return dir;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Autowired
    private MockMvc mockMvc;

    private static RequestPostProcessor user() {
        return oidcLogin().idToken(token -> token.claim("tenant_id", "tenant_dev").claim("email", "ada@example.com").claim("name", "Ada"))
                .authorities(new SimpleGrantedAuthority("ROLE_TENANT_ADMIN"));
    }

    @Test
    void servesTheScriptAndTheStyleWithTheirTypesAndRevalidation() throws Exception {
        MockHttpServletResponse js = mockMvc.perform(get("/app-assets/renderer.js").with(user())).andReturn().getResponse();
        assertThat(js.getStatus()).isEqualTo(200);
        assertThat(js.getContentType()).startsWith("text/javascript");
        assertThat(js.getContentAsString()).isEqualTo("export const r = 1;");
        assertThat(js.getHeader("Cache-Control")).contains("no-cache").contains("private");
        assertThat(js.getHeader("Cross-Origin-Resource-Policy")).isEqualTo("same-origin");
        MockHttpServletResponse css = mockMvc.perform(get("/app-assets/renderer.css").with(user())).andReturn().getResponse();
        assertThat(css.getStatus()).isEqualTo(200);
        assertThat(css.getContentType()).startsWith("text/css");
        String etag = js.getHeader("ETag");
        assertThat(etag).isNotNull();
        MockHttpServletResponse again = mockMvc.perform(get("/app-assets/renderer.js").with(user()).header("If-None-Match", etag))
                .andReturn().getResponse();
        assertThat(again.getStatus()).isEqualTo(304);
        assertThat(again.getContentAsByteArray()).isEmpty();
    }

    @Test
    void anAnonymousRequestIsSentToTheLoginAndGetsNoCode() throws Exception {
        MockHttpServletResponse response = mockMvc.perform(get("/app-assets/renderer.js")).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(302);
        assertThat(response.getContentAsString()).doesNotContain("export");
    }

    @Test
    void nothingElseUnderTheAssetsPathIsServed() throws Exception {
        for (String path : new String[] {"/app-assets/other.js", "/app-assets/renderer.js.map", "/app-assets/../renderer.js"}) {
            assertThat(mockMvc.perform(get(path).with(user())).andReturn().getResponse().getStatus()).as(path).isIn(400, 404);
        }
    }
}
