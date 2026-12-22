package be.myrmacta.infrastructure.web.promotion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import be.myrmacta.support.OidcClientTestConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;

/** Sans {@code app.ui.renderer.dir}, les deux adresses répondent 404 (échec fermé). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(OidcClientTestConfiguration.class)
class UiRendererUnavailableApiTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void withoutARendererBothAddressesAre404() throws Exception {
        for (String path : new String[] {"/app-assets/renderer.js", "/app-assets/renderer.css"}) {
            var response = mockMvc.perform(get(path).with(oidcLogin().idToken(t -> t.claim("tenant_id", "tenant_dev"))
                    .authorities(new SimpleGrantedAuthority("ROLE_TENANT_ADMIN")))).andReturn().getResponse();
            assertThat(response.getStatus()).as(path).isEqualTo(404);
            assertThat(response.getContentAsByteArray()).isEmpty();
        }
    }
}
