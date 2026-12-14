package be.myrmacta.infrastructure.web.promotion;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import be.myrmacta.domain.promotion.port.out.UiAppRepository;
import be.myrmacta.domain.user.port.in.UserGroupsUseCase;
import be.myrmacta.support.OidcClientTestConfiguration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** Administration de l'accès aux interfaces applicatives (A3b.1) par la vraie chaîne HTTP et sécurité. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(OidcClientTestConfiguration.class)
class UiAppAccessApiTest {

    private static final String TENANT = "tenant_dev";

    @Autowired private MockMvc mockMvc;
    @Autowired private UiAppRepository repository;
    @Autowired private UserGroupsUseCase userGroups;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    @AfterEach
    void wipe() {
        jdbc.update("delete from ui_app_access");
        jdbc.update("delete from ui_app");
        userGroups.list().stream().filter(g -> g.code().startsWith("ACCESS_")).forEach(g -> userGroups.delete(g.code()));
    }

    private static RequestPostProcessor admin() {
        return oidcLogin().idToken(t -> t.claim("tenant_id", TENANT).claim("email", "admin@example.org"))
                .authorities(new SimpleGrantedAuthority("ROLE_TENANT_ADMIN"));
    }

    private static RequestPostProcessor plain() {
        return oidcLogin().idToken(t -> t.claim("tenant_id", TENANT).claim("email", "ada@example.org"))
                .authorities(new SimpleGrantedAuthority("ROLE_WORKFLOW_ADMIN"));
    }

    private void install(String id) {
        repository.replace(TENANT, id, Map.of("app.yaml", "id: " + id + "\n"), "sha", "u1", Instant.parse("2026-12-14T10:00:00Z"));
    }

    @Test
    void anAdminSetsAndListsTheGroupsOfAnInterface() throws Exception {
        install("demo");
        install("alpha");
        userGroups.create("ACCESS_RH", "RH", null);
        userGroups.create("ACCESS_IT", "IT", null);
        mockMvc.perform(put("/api/ui-apps/demo/access").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"groups\":[\"ACCESS_RH\",\"ACCESS_IT\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value("demo"))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.groups[0]").value("ACCESS_IT"))
                .andExpect(jsonPath("$.groups[1]").value("ACCESS_RH"));
        mockMvc.perform(get("/api/ui-apps").with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value("alpha"))
                .andExpect(jsonPath("$[0].groups").isEmpty())
                .andExpect(jsonPath("$[1].id").value("demo"))
                .andExpect(jsonPath("$[1].groups.length()").value(2));
        // remplacer, puis retirer tout accès
        mockMvc.perform(put("/api/ui-apps/demo/access").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"groups\":[\"ACCESS_RH\"]}"))
                .andExpect(jsonPath("$.groups.length()").value(1));
        mockMvc.perform(put("/api/ui-apps/demo/access").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"groups\":[]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.groups").isEmpty());
    }

    @Test
    void refusesWhatIsNotValid() throws Exception {
        install("demo");
        userGroups.create("ACCESS_RH", "RH", null);
        String ok = "{\"groups\":[\"ACCESS_RH\"]}";
        mockMvc.perform(put("/api/ui-apps/ghost/access").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(ok))
                .andExpect(status().isNotFound());
        for (String body : new String[] {"{\"groups\":[\"NOPE\"]}", "{\"groups\":[\"rh\"]}", "{}", "{\"groups\":null}"}) {
            mockMvc.perform(put("/api/ui-apps/demo/access").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void duplicatesOrTooManyGroupsAreRefusedBeforeAnyLookup() throws Exception {
        install("demo");
        userGroups.create("ACCESS_RH", "RH", null);
        StringBuilder many = new StringBuilder("{\"groups\":[");
        for (int i = 0; i < 51; i++) {
            many.append(i == 0 ? "" : ",").append("\"ACCESS_RH\"");   // 51 doublons : refusés sur la taille de la liste reçue
        }
        many.append("]}");
        mockMvc.perform(put("/api/ui-apps/demo/access").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(many.toString()))
                .andExpect(status().isBadRequest());
        mockMvc.perform(put("/api/ui-apps/demo/access").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"groups\":[\"ACCESS_RH\",\"ACCESS_RH\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.groups.length()").value(1));
    }

    @Test
    void onlyTheTenantAdministratorWithCsrfCanChangeOrListTheAccess() throws Exception {
        install("demo");
        userGroups.create("ACCESS_RH", "RH", null);
        String ok = "{\"groups\":[\"ACCESS_RH\"]}";
        mockMvc.perform(get("/api/ui-apps").with(plain())).andExpect(status().isForbidden());
        mockMvc.perform(put("/api/ui-apps/demo/access").with(plain()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(ok))
                .andExpect(status().isForbidden());
        mockMvc.perform(put("/api/ui-apps/demo/access").with(admin()).contentType(MediaType.APPLICATION_JSON).content(ok))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/ui-apps")).andExpect(status().is4xxClientError());
    }
}
