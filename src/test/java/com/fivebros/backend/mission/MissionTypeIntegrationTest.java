package com.fivebros.backend.mission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.security.Role;
import com.fivebros.backend.support.ApiIntegrationTest;

class MissionTypeIntegrationTest extends ApiIntegrationTest {

    private static final String PATH = "/api/v1/mission-types";

    @Autowired
    JdbcTemplate jdbc;

    /** Chỉ dọn dòng của test này, các test khác dùng chung database. */
    @AfterEach
    void removeTypes() {
        for (String table : List.of("mission_type_departure_modes", "mission_type_capabilities")) {
            jdbc.update("DELETE FROM public." + table
                    + " WHERE mission_type_id IN (SELECT id FROM public.mission_types WHERE code LIKE 'CFG_%')");
        }
        jdbc.update("DELETE FROM public.mission_types WHERE code LIKE 'CFG_%'");
    }

    @Test
    void adminCreatesATypeThatCustomersCanThenChoose() throws Exception {
        String token = login(admin);
        send(post(PATH), token, details(Map.of("code", "CFG_SPRAY")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.defaultDepartureMode").value("FROM_STATION"))
                .andExpect(jsonPath("$.departureModes.length()").value(2))
                .andExpect(jsonPath("$.operatingParameters[0].value").value(3.5))
                .andExpect(jsonPath("$.capabilities").isEmpty())
                .andExpect(jsonPath("$.active").value(true));

        // TicketRequirements đọc đúng khóa này để kiểm tra phiếu khi khách gửi.
        assertThat(jdbc.queryForObject(
                        "SELECT required_field_schema->>'required' FROM public.mission_types WHERE code = 'CFG_SPRAY'",
                        String.class))
                .isEqualTo("[\"cropType\", \"timeWindow\"]");

        JsonNode choice = available(login(account(Role.CUSTOMER))).get(0);
        assertThat(choice.propertyNames())
                .containsExactlyInAnyOrder("id", "code", "name", "description", "requiredFields");
        assertThat(event("CREATE").get("entity_key")).isEqualTo("CFG_SPRAY");
    }

    @Test
    void updatingReplacesTheDetailsButKeepsCodeAndCapabilities() throws Exception {
        JsonNode created = create();
        String expert = login(account(Role.EXPERT));
        JsonNode capable = json(send(
                        put(path(created) + "/capabilities"),
                        expert,
                        Map.of(
                                "capabilities",
                                List.of("spray"),
                                "reason",
                                "Cần bình phun",
                                "version",
                                version(created)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.capabilities[0]").value("SPRAY")));
        assertThat(version(capable)).isGreaterThan(version(created));

        send(
                        put(path(created)),
                        login(admin),
                        details(Map.of(
                                "name", " Phun mới ",
                                "requiredFields", List.of(),
                                "departureModes", List.of("ON_SITE"),
                                "defaultDepartureMode", "ON_SITE",
                                "operatingParameters", List.of(),
                                "reason", " Gọn lại ",
                                "version", version(capable))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("CFG_SPRAY"))
                .andExpect(jsonPath("$.name").value("Phun mới"))
                .andExpect(jsonPath("$.requiredFields").isEmpty())
                .andExpect(jsonPath("$.departureModes.length()").value(1))
                .andExpect(jsonPath("$.defaultDepartureMode").value("ON_SITE"))
                .andExpect(jsonPath("$.capabilities[0]").value("SPRAY"));

        List<String> reasons = jdbc.queryForList(
                "SELECT reason FROM public.audit_events WHERE entity_type = 'MISSION_TYPE' AND action_code = 'UPDATE'"
                        + " ORDER BY occurred_at",
                String.class);
        assertThat(reasons).containsExactly("Cần bình phun", "Gọn lại");
    }

    @Test
    void switchingTheDefaultModeLeavesExactlyOneDefault() throws Exception {
        JsonNode created = create();
        send(
                        put(path(created)),
                        login(admin),
                        details(Map.of(
                                "defaultDepartureMode", "ON_SITE", "reason", "Đổi", "version", version(created))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultDepartureMode").value("ON_SITE"));
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM public.mission_type_departure_modes m JOIN public.mission_types t"
                                + " ON t.id = m.mission_type_id WHERE t.code = 'CFG_SPRAY' AND m.default_mode",
                        Integer.class))
                .isEqualTo(1);
    }

    @Test
    void aStoppedTypeDisappearsForCustomersAndComesBackWhenReused() throws Exception {
        JsonNode created = create();
        String token = login(admin);
        String customer = login(account(Role.CUSTOMER));
        send(put(path(created) + "/status"), token, Map.of("active", false, "reason", " ", "version", 0))
                .andExpect(status().isBadRequest());

        JsonNode stopped = json(send(
                        put(path(created) + "/status"),
                        token,
                        Map.of("active", false, "reason", "Tạm dừng", "version", version(created)))
                .andExpect(status().isOk()));
        assertThat(available(customer)).isEmpty();
        assertThat(event("DEACTIVATE").get("reason")).isEqualTo("Tạm dừng");

        send(
                        put(path(created) + "/status"),
                        token,
                        Map.of("active", true, "reason", "Mở lại", "version", version(stopped)))
                .andExpect(status().isOk());
        assertThat(available(customer)).hasSize(1);
    }

    @Test
    void aStaleVersionAndADuplicateCodeAreRejected() throws Exception {
        JsonNode created = create();
        String token = login(admin);
        send(post(PATH), token, details(Map.of("code", "CFG_SPRAY")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MISSION_TYPE_CODE_EXISTS"));

        Map<String, Object> change = details(Map.of("name", "Lần 1", "reason", "Sửa", "version", version(created)));
        send(put(path(created)), token, change).andExpect(status().isOk());
        send(put(path(created)), token, change)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        send(
                        put(path(created) + "/capabilities"),
                        login(account(Role.EXPERT)),
                        Map.of("capabilities", List.of("SPRAY"), "reason", "Sửa", "version", version(created)))
                .andExpect(status().isConflict());
    }

    @Test
    void wrongDetailsAreRejected() throws Exception {
        String token = login(admin);
        Map<String, Object> height = Map.of("key", "do_cao", "label", "Độ cao", "unit", "m", "value", 3);
        for (Map<String, Object> wrong : List.<Map<String, Object>>of(
                Map.of("code", "cfg spray"),
                Map.of("name", " "),
                // Cánh đồng luôn bắt buộc sẵn; nếu nhận vào đây thì khách không gửi được phiếu.
                Map.of("requiredFields", List.of("field")),
                Map.of("departureModes", List.of()),
                Map.of("departureModes", List.of("ON_SITE")),
                Map.of("operatingParameters", List.of(height, height)))) {
            send(post(PATH), token, details(wrong)).andExpect(status().isBadRequest());
        }
        assertThat(available(token)).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(Role.class)
    void eachRoleOnlyDoesItsOwnPart(Role role) throws Exception {
        JsonNode created = create();
        String token = login(role == Role.ADMIN ? admin : role == Role.OPERATOR ? operator : account(role));
        boolean isAdmin = role == Role.ADMIN;
        boolean reads = isAdmin || role == Role.EXPERT || role == Role.MANAGER;

        mvc.perform(get(PATH).header("Authorization", bearer(token)))
                .andExpect(reads ? status().isOk() : status().isForbidden());
        send(post(PATH), token, details(Map.of("code", "CFG_OTHER")))
                .andExpect(isAdmin ? status().isCreated() : status().isForbidden());
        // Sai version nên không role nào sửa được thật; người có quyền nhận 409, còn lại 403.
        send(put(path(created)), token, details(Map.of("reason", "Thử", "version", 99)))
                .andExpect(isAdmin ? status().isConflict() : status().isForbidden());
        send(put(path(created) + "/status"), token, Map.of("active", false, "reason", "Thử", "version", 99))
                .andExpect(isAdmin ? status().isConflict() : status().isForbidden());
        send(
                        put(path(created) + "/capabilities"),
                        token,
                        Map.of("capabilities", List.of("SPRAY"), "reason", "Thử", "version", 99))
                .andExpect(role == Role.EXPERT ? status().isConflict() : status().isForbidden());
    }

    @Test
    void nothingIsVisibleWithoutSigningIn() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        mvc.perform(get(PATH + "/available")).andExpect(status().isUnauthorized());
    }

    private JsonNode create() throws Exception {
        return json(send(post(PATH), login(admin), details(Map.of())).andExpect(status().isCreated()));
    }

    private Map<String, Object> details(Map<String, Object> changes) {
        Map<String, Object> request = new HashMap<>(Map.of(
                "code",
                "CFG_SPRAY",
                "name",
                "Phun thử",
                "requiredFields",
                List.of("timeWindow", "cropType"),
                "departureModes",
                List.of("ON_SITE", "FROM_STATION"),
                "defaultDepartureMode",
                "FROM_STATION",
                "operatingParameters",
                List.of(Map.of("key", "do_cao_bay", "label", "Độ cao bay", "unit", "m", "value", 3.5))));
        request.putAll(changes);
        return request;
    }

    private UserAccount account(Role role) {
        return users.saveAndFlush(new UserAccount(
                role.name().toLowerCase() + "@example.test",
                role.label(),
                passwords.encode(PASSWORD),
                Set.of(role),
                clock.instant()));
    }

    private JsonNode available(String token) throws Exception {
        return json(mvc.perform(get(PATH + "/available").header("Authorization", bearer(token)))
                .andExpect(status().isOk()));
    }

    private ResultActions send(MockHttpServletRequestBuilder request, String token, Map<String, Object> content)
            throws Exception {
        return mvc.perform(request.header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(content)));
    }

    private Map<String, Object> event(String action) {
        return jdbc.queryForMap(
                "SELECT entity_key, reason FROM public.audit_events WHERE entity_type = 'MISSION_TYPE'"
                        + " AND action_code = ?",
                action);
    }

    private JsonNode json(ResultActions result) throws Exception {
        return read(result.andReturn().getResponse().getContentAsString());
    }

    private static String path(JsonNode type) {
        return PATH + "/" + type.get("id").asString();
    }

    private static long version(JsonNode type) {
        return type.get("version").asLong();
    }
}
