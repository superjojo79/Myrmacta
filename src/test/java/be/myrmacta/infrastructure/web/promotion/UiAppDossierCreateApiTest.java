package be.myrmacta.infrastructure.web.promotion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import be.myrmacta.domain.user.model.KnownUser;
import be.myrmacta.domain.user.port.out.KnownUserRepository;
import be.myrmacta.support.OidcClientTestConfiguration;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import be.myrmacta.domain.user.port.in.UserGroupsUseCase;
import be.myrmacta.domain.promotion.port.out.UiAppRepository;
import be.myrmacta.domain.promotion.port.in.UiAppAccessUseCase;
import org.junit.jupiter.api.AfterEach;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;

/** Création atomique d'un dossier depuis une interface applicative (A3c.2) : chaîne HTTP réelle, tâches de l'utilisateur limitées aux types déclarés. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(OidcClientTestConfiguration.class)
class UiAppDossierCreateApiTest {

    private static final String TENANT = "tenant_dev";
    private static final ObjectMapper JSON = JsonMapper.builder().build();

    @Autowired private MockMvc mockMvc;
    @Autowired private KnownUserRepository knownUsers;
    @Autowired private UiAppRepository repository;
    @Autowired private UiAppAccessUseCase accessUseCase;
    @Autowired private UserGroupsUseCase userGroups;
    @Autowired private JdbcTemplate jdbc;

    @AfterEach
    void clean() {
        jdbc.update("delete from ui_app_access");
        jdbc.update("delete from ui_app");
    }

    @Test
    void creatingOpensAndStartsInOneCallAndClosesTheDossierWhenTheStartFails() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
        String group = "COMPTA_" + suffix;
        String declared = "FACTURE_" + suffix;
        String broken = "CASSE_" + suffix;
        String other = "AUTRE_" + suffix;
        String alice = "alice-" + suffix;
        String bob = "bob-" + suffix;
        known(alice, Set.of());
        known(bob, Set.of());
        mockMvc.perform(post("/api/user-groups").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + group + "\",\"label\":\"Comptabilité\",\"idpGroup\":\"/services/" + suffix + "\"}"))
                .andExpect(status().isCreated());
        mockMvc.perform(put("/api/user-groups/{code}/members/{userId}", group, alice).with(admin()).with(csrf())).andExpect(status().isOk());
        configure(declared, "traiterA" + suffix, group, List.of(alice));
        configure(other, "traiterB" + suffix, group, List.of(alice));
        // type déclaré dont le processus n'est pas déployé : le démarrage échoue
        mockMvc.perform(post("/api/dossier-types").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + broken + "\",\"label\":\"Cassé\",\"workflowKey\":\"absent" + suffix
                                + "\",\"active\":true,\"allowUnknownFields\":false,\"fieldDefinitions\":[]}"))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/dossier-types/{code}/acl", broken).with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"subjectUserId\":\"" + alice + "\",\"permission\":\"EDIT\"}"))
                .andExpect(status().isNoContent());
        String appGroup = "PORTAL_" + suffix;
        userGroups.create(appGroup, "Portail", "idp-" + suffix);
        userGroups.addMember(appGroup, alice);
        repository.replace(TENANT, "creation", Map.of("app.yaml", "ui-format: 0.1.0\nid: creation\ndossier-types: [" + declared + ", "
                + broken + "]\n"), "sha-creation-" + suffix, "u1", Instant.parse("2026-12-15T10:00:00Z"));
        accessUseCase.setGroups("creation", Set.of(appGroup));
        String body = "{\"type\":\"" + declared + "\",\"fields\":{\"objet\":\"Facture 1\"}}";

        assertThat(create(user(alice), body, false).getStatus()).isEqualTo(403);
        assertThat(create(user(bob), body, true).getStatus()).isEqualTo(404);
        assertThat(create(user(alice), body.replace(declared, other), true).getStatus()).isEqualTo(404);
        assertThat(create(user(alice), "{}", true).getStatus()).isEqualTo(404);
        assertThat(create(user(alice), "{\"type\":\"" + declared + "\",\"label\":\"" + "x".repeat(201) + "\"}", true).getStatus())
                .isEqualTo(400);

        // champ obligatoire absent : refusé par les mêmes règles que /api/dossiers, rien n'est créé
        int typed = dossiersOf(declared, alice).size();
        MockHttpServletResponse invalid = create(user(alice), "{\"type\":\"" + declared + "\"}", true);
        assertThat(invalid.getStatus()).isEqualTo(400);
        assertThat(invalid.getContentAsString()).isEqualTo("{\"errors\":[{\"field\":\"objet\",\"code\":\"REQUIRED\"}]}");
        assertThat(dossiersOf(declared, alice).size()).isEqualTo(typed);

        MockHttpServletResponse created = create(user(alice), body, true);
        assertThat(created.getStatus()).isEqualTo(201);
        String id = JSON.readTree(created.getContentAsString()).get("id").asString();
        JsonNode dossier = read(id, alice);
        assertThat(dossier.get("status").asString()).isEqualTo("EN_COURS");
        assertThat(dossier.get("label").asString()).isEqualTo("Facture");
        assertThat(mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/app/creation/api/tasks")
                        .with(user(alice))).andReturn().getResponse().getContentAsString()).contains(id);

        // sans clé ou clé malformée : 400 ; même clé : le même dossier, rien de plus ; même clé pour un autre type : 422
        assertThat(create(user(alice), body, true, null).getStatus()).isEqualTo(400);
        assertThat(create(user(alice), body, true, "court").getStatus()).isEqualTo(400);
        String key = "clef-" + suffix;
        MockHttpServletResponse first = create(user(alice), body, true, key);
        assertThat(first.getStatus()).isEqualTo(201);
        int count = dossiersOf(declared, alice).size();
        MockHttpServletResponse again = create(user(alice), body, true, key);
        assertThat(again.getStatus()).isEqualTo(200);
        assertThat(JSON.readTree(again.getContentAsString()).get("id")).isEqualTo(JSON.readTree(first.getContentAsString()).get("id"));
        assertThat(dossiersOf(declared, alice).size()).isEqualTo(count);
        assertThat(create(user(alice), "{\"type\":\"" + broken + "\"}", true, key).getStatus()).isEqualTo(422);
        // un refus de validation rend la clé : le renvoi corrigé avec la même clé crée
        String retried = "essai-" + suffix;
        assertThat(create(user(alice), "{\"type\":\"" + declared + "\"}", true, retried).getStatus()).isEqualTo(400);
        assertThat(create(user(alice), body, true, retried).getStatus()).isEqualTo(201);

        String path = "/app/creation/api/dossiers/" + id;
        long version = JSON.readTree(mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path)
                .with(user(alice))).andReturn().getResponse().getContentAsString()).get("version").asLong();
        assertThat(update(path, user(bob), version, "x").getStatus()).isEqualTo(404);
        assertThat(update(path, user(alice), version + 1, "x").getStatus()).isEqualTo(409);
        assertThat(update(path, user(alice), null, "x").getStatus()).isEqualTo(400);
        assertThat(update(path, user(alice), version, "").getContentAsString()).contains("\"code\":\"REQUIRED\"");
        assertThat(update(path, user(alice), version, "Facture 2").getStatus()).isEqualTo(200);
        assertThat(read(id, alice).get("fields").get("objet").asString()).isEqualTo("Facture 2");

        // processus non configuré : refusé avant toute création
        int before = dossiersOf(broken, alice).size();
        assertThat(create(user(alice), "{\"type\":\"" + broken + "\"}", true).getStatus()).isEqualTo(422);
        assertThat(dossiersOf(broken, alice).size()).isEqualTo(before);

        // configuré mais non déployé : le démarrage échoue après la création, le dossier est clos
        workflowConfig("absent" + suffix, "EN_COURS", "\"OUVERT\",\"EN_COURS\"");
        assertThat(create(user(alice), "{\"type\":\"" + broken + "\"}", true).getStatus()).isEqualTo(422);
        JsonNode after = dossiersOf(broken, alice);
        assertThat(after.size()).isEqualTo(before + 1);
        assertThat(after.get(0).get("status").asString()).isEqualTo("CLOTURE");

        // le démarrage passe lui-même à OUVERT : on part du brouillon, pas de transition OUVERT vers OUVERT
        jdbc.update("update workflow_type_config set on_start_dossier_status = 'OUVERT', allowed_dossier_statuses = "
                + "'[\"DRAFT\",\"OUVERT\"]' where workflow_key = ?", "traiterA" + suffix);
        MockHttpServletResponse opened = create(user(alice), body, true);
        assertThat(opened.getStatus()).isEqualTo(201);
        assertThat(JSON.readTree(opened.getContentAsString()).get("status").asString()).isEqualTo("OUVERT");
    }

    private void workflowConfig(String key, String onStart, String allowed) throws Exception {
        mockMvc.perform(post("/api/workflow-type-configs").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workflowKey\":\"" + key + "\",\"label\":\"Test\",\"onStartDossierStatus\":\"" + onStart
                                + "\",\"allowedDossierStatuses\":[" + allowed + "],\"statusDefinitions\":[{\"code\":\"OUVERTE\","
                                + "\"label\":\"Ouverte\",\"initial\":true,\"outcome\":\"NONE\"}]}"))
                .andExpect(status().isCreated());
    }

    private MockHttpServletResponse update(String path, RequestPostProcessor who, Long version, String objet) throws Exception {
        String body = "{\"fields\":{\"objet\":\"" + objet + "\"}" + (version == null ? "" : ",\"expectedVersion\":" + version) + "}";
        return mockMvc.perform(patch(path).with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn().getResponse();
    }

    private JsonNode read(String id, String who) throws Exception {
        return JSON.readTree(mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/dossiers/" + id)
                .with(user(who))).andReturn().getResponse().getContentAsString());
    }

    private JsonNode dossiersOf(String type, String who) throws Exception {
        return JSON.readTree(mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/dossiers?type=" + type)
                .with(user(who))).andReturn().getResponse().getContentAsString()).get("content");
    }

    private MockHttpServletResponse create(RequestPostProcessor who, String body, boolean withCsrf) throws Exception {
        return create(who, body, withCsrf, UUID.randomUUID().toString());
    }

    private MockHttpServletResponse create(RequestPostProcessor who, String body, boolean withCsrf, String key) throws Exception {
        var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/app/creation/api/dossiers").with(who)
                .contentType(MediaType.APPLICATION_JSON).content(body);
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        return mockMvc.perform(withCsrf ? request.with(csrf()) : request).andReturn().getResponse();
    }

    private void known(String userId, Set<String> idpGroups) {
        knownUsers.upsert(new KnownUser(TENANT, userId, userId, null, Set.of("DOSSIER_MANAGER"), idpGroups,
                Instant.parse("2026-10-31T08:00:00Z")));
    }

    private void configure(String type, String process, String group, List<String> editors) throws Exception {
        RequestPostProcessor admin = admin();
        mockMvc.perform(post("/api/dossier-types").with(admin).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code":"%s","label":"Facture","workflowKey":"%s","active":true,"allowUnknownFields":false,
                                 "fieldDefinitions":[{"name":"objet","label":"Objet","type":"STRING","required":true}]}
                                """.formatted(type, process)))
                .andExpect(status().isCreated());
        for (String editor : editors) {
            mockMvc.perform(post("/api/dossier-types/{code}/acl", type).with(admin).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"subjectUserId\":\"" + editor + "\",\"permission\":\"EDIT\"}"))
                    .andExpect(status().isNoContent());
        }
        mockMvc.perform(post("/api/workflow-type-configs").with(admin).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"workflowKey":"%s","label":"Traiter une facture","onStartDossierStatus":"EN_COURS",
                                 "allowedDossierStatuses":["OUVERT","EN_COURS"],
                                 "statusDefinitions":[{"code":"OUVERTE","label":"Ouverte","initial":true,"outcome":"NONE"}]}
                                """.formatted(process)))
                .andExpect(status().isCreated());
        String bpmn = """
                <?xml version="1.0" encoding="UTF-8"?>
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn"
                             targetNamespace="http://myrmacta/test">
                  <process id="%s" name="Traiter une facture" isExecutable="true">
                    <startEvent id="debut"/>
                    <userTask id="traiter" name="Traiter la facture" flowable:candidateGroups="%s"/>
                    <endEvent id="fin"/>
                    <sequenceFlow id="f1" sourceRef="debut" targetRef="traiter"/>
                    <sequenceFlow id="f2" sourceRef="traiter" targetRef="fin"/>
                  </process>
                </definitions>
                """.formatted(process, group);
        mockMvc.perform(multipart("/api/workflow-bpmn-deployments").file(new MockMultipartFile("file", process + ".bpmn20.xml",
                                "application/xml", bpmn.getBytes(StandardCharsets.UTF_8)))
                        .with(admin).with(csrf()))
                .andExpect(status().isCreated());
    }

    private static RequestPostProcessor admin() {
        return oidcLogin().idToken(token -> token.subject("admin-ui-taches").claim("tenant_id", TENANT))
                .authorities(new SimpleGrantedAuthority("ROLE_TENANT_ADMIN"));
    }

    private static RequestPostProcessor user(String subject) {
        return oidcLogin().idToken(token -> token.subject(subject).claim("tenant_id", TENANT))
                .authorities(new SimpleGrantedAuthority("ROLE_DOSSIER_MANAGER"));
    }
}
