package be.myrmacta.infrastructure.web.overlay;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import be.myrmacta.support.OidcClientTestConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** TODO §163 (D-OVERLAY-ADMIN) — overlays désactivés (par défaut) : la lecture est vide, toute écriture est refusée (409). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(OidcClientTestConfiguration.class)
class OverlayAdminDisabledApiTest {

    @Autowired private MockMvc mockMvc;

    private static RequestPostProcessor admin() {
        return oidcLogin().idToken(t -> t.claim("tenant_id", "tenant_dev").claim("email", "admin@example.org"))
                .authorities(new SimpleGrantedAuthority("ROLE_TENANT_ADMIN"));
    }

    @Test
    void readsAreEmptyAndWritesAreRefused() throws Exception {
        mockMvc.perform(get("/api/overlays").with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.installed").isEmpty());
        mockMvc.perform(post("/api/overlays/rescan").with(admin()).with(csrf())).andExpect(status().isConflict());
        mockMvc.perform(delete("/api/overlays/probe").with(admin()).with(csrf())).andExpect(status().isConflict());
        mockMvc.perform(post("/api/overlays/revocations").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"hash\",\"value\":\"" + "a".repeat(64) + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("overlays are disabled on this instance"));
    }
}
