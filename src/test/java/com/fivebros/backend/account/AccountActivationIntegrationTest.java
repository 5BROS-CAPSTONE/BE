package com.fivebros.backend.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import com.fivebros.backend.support.ApiIntegrationTest;

/** AUTH-02: Admin không đặt mật khẩu cho khách; khách tự đặt qua link kích hoạt dùng một lần. */
class AccountActivationIntegrationTest extends ApiIntegrationTest {

    /** Giá trị ban đầu trong bảng system_settings. */
    private static final Duration ACTIVATION_LINK_TTL = Duration.ofHours(72);

    private static final String NEW_PASSWORD = "Khach-Tu-Dat-2026";

    private String createCustomer(String token, String email) throws Exception {
        String response = mvc.perform(post("/api/v1/users")
                        .header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("email", email, "fullName", "Khach Hang", "roles", Set.of("CUSTOMER")))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.activationPending").value(true))
                .andReturn()
                .getResponse()
                .getContentAsString();
        return read(response).get("id").asString();
    }

    private ResultActions issueLink(String token, Object id) throws Exception {
        return mvc.perform(post("/api/v1/users/" + id + "/activation-link").header("Authorization", bearer(token)));
    }

    private String linkToken(String token, Object id) throws Exception {
        String response = issueLink(token, id)
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.expiresAt").exists())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return read(response).get("token").asString();
    }

    private ResultActions activate(String linkToken, String password) throws Exception {
        return mvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("token", linkToken, "password", password))));
    }

    private ResultActions loginAs(String email, String password) throws Exception {
        return mvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("email", email, "password", password))));
    }

    @Test
    void customerSetsOwnPasswordThroughTheLinkAndCanThenLogIn() throws Exception {
        String token = login(admin);
        String id = createCustomer(token, "kich-hoat@example.test");
        String link = linkToken(token, id);

        activate(link, NEW_PASSWORD).andExpect(status().isNoContent());

        loginAs("kich-hoat@example.test", NEW_PASSWORD)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.activationPending").value(false));
        mvc.perform(get("/api/v1/users/" + id).header("Authorization", bearer(token)))
                .andExpect(jsonPath("$.activationPending").value(false));
        // Chỉ lưu SHA-256 của token, không lưu token gốc.
        assertThat(activationTokens.findAll()).singleElement().satisfies(saved -> assertThat(saved.isUsed())
                .isTrue());
    }

    @Test
    void customerCannotLogInBeforeActivation() throws Exception {
        String token = login(admin);
        createCustomer(token, "chua-kich-hoat@example.test");
        loginAs("chua-kich-hoat@example.test", PASSWORD).andExpect(status().isUnauthorized());
        loginAs("chua-kich-hoat@example.test", "").andExpect(status().isBadRequest());
    }

    @Test
    void adminCannotChooseOrResetACustomerPassword() throws Exception {
        String token = login(admin);
        mvc.perform(post("/api/v1/users")
                        .header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of(
                                "email",
                                "co-mat-khau@example.test",
                                "fullName",
                                "Khach Hang",
                                "password",
                                PASSWORD,
                                "roles",
                                Set.of("CUSTOMER")))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CUSTOMER_PASSWORD_NOT_ALLOWED"));
        assertThat(users.findByEmail("co-mat-khau@example.test")).isEmpty();

        String id = createCustomer(token, "dat-lai@example.test");
        mvc.perform(put("/api/v1/users/" + id + "/password")
                        .header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("password", PASSWORD))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CUSTOMER_PASSWORD_BY_LINK"));
    }

    @Test
    void staffAccountsStillNeedAnAdminPassword() throws Exception {
        String token = login(admin);
        mvc.perform(post("/api/v1/users")
                        .header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of(
                                "email", "nv@example.test", "fullName", "Nhan Vien", "roles", Set.of("OPERATOR")))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PASSWORD_REQUIRED"));
        issueLink(token, operator.getId())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NOT_A_CUSTOMER"));
        mvc.perform(get("/api/v1/users/" + operator.getId()).header("Authorization", bearer(token)))
                .andExpect(jsonPath("$.activationPending").value(false));
    }

    @Test
    void linkWorksOnlyOnce() throws Exception {
        String token = login(admin);
        String link = linkToken(token, createCustomer(token, "mot-lan@example.test"));
        activate(link, NEW_PASSWORD).andExpect(status().isNoContent());
        activate(link, "Mat-Khau-Khac-2026")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ACTIVATION_TOKEN_INVALID"));
        loginAs("mot-lan@example.test", NEW_PASSWORD).andExpect(status().isOk());
    }

    @Test
    void newLinkReplacesTheOldOne() throws Exception {
        String token = login(admin);
        String id = createCustomer(token, "link-moi@example.test");
        String first = linkToken(token, id);
        String second = linkToken(token, id);
        activate(first, NEW_PASSWORD)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ACTIVATION_TOKEN_INVALID"));
        activate(second, NEW_PASSWORD).andExpect(status().isNoContent());
    }

    @Test
    void forgottenPasswordIsResetWithANewLinkAndOldSessionsEnd() throws Exception {
        String token = login(admin);
        String id = createCustomer(token, "quen-mat-khau@example.test");
        activate(linkToken(token, id), NEW_PASSWORD).andExpect(status().isNoContent());
        String session = read(loginAs("quen-mat-khau@example.test", NEW_PASSWORD)
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .get("accessToken")
                .asString();

        activate(linkToken(token, id), "Mat-Khau-Moi-2027").andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/auth/me").header("Authorization", bearer(session)))
                .andExpect(status().isUnauthorized());
        loginAs("quen-mat-khau@example.test", NEW_PASSWORD).andExpect(status().isUnauthorized());
        loginAs("quen-mat-khau@example.test", "Mat-Khau-Moi-2027")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.activationPending").value(false));
    }

    @Test
    void expiredLinkIsRejected() throws Exception {
        String token = login(admin);
        UUID id = UUID.fromString(createCustomer(token, "het-han@example.test"));
        String raw = "het-han-token";
        Instant created = clock.instant().minus(ACTIVATION_LINK_TTL.plus(Duration.ofMinutes(1)));
        activationTokens.saveAndFlush(
                new AccountActivationToken(id, sha256(raw), admin.getId(), created, created.plus(ACTIVATION_LINK_TTL)));

        activate(raw, NEW_PASSWORD)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ACTIVATION_TOKEN_EXPIRED"));
        loginAs("het-han@example.test", NEW_PASSWORD).andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsUnknownTokensAndWeakPasswords() throws Exception {
        activate("khong-ton-tai", NEW_PASSWORD)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ACTIVATION_TOKEN_INVALID"));

        String token = login(admin);
        String link = linkToken(token, createCustomer(token, "mat-khau-yeu@example.test"));
        activate(link, "ngan")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        // Mật khẩu sai định dạng không làm mất link.
        activate(link, NEW_PASSWORD).andExpect(status().isNoContent());
    }

    @Test
    void lockedCustomersGetNoLinkAndCannotActivate() throws Exception {
        String token = login(admin);
        String id = createCustomer(token, "bi-khoa@example.test");
        String link = linkToken(token, id);
        mvc.perform(put("/api/v1/users/" + id)
                        .header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of(
                                "email", "bi-khoa@example.test", "fullName", "Khach Hang", "status", "DISABLED"))))
                .andExpect(status().isOk());

        issueLink(token, id)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ACCOUNT_DISABLED"));
        activate(link, NEW_PASSWORD)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCOUNT_DISABLED"));
    }

    @Test
    void onlyAdministratorsIssueLinks() throws Exception {
        String token = login(admin);
        String id = createCustomer(token, "phan-quyen@example.test");
        issueLink(login(operator), id).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/users/" + id + "/activation-link")).andExpect(status().isUnauthorized());
        issueLink(token, UUID.randomUUID())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("USER_NOT_FOUND"));
        assertThat(activationTokens.count()).isZero();
    }

    private static String sha256(String value) throws Exception {
        return HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    }
}
