package com.fivebros.backend.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import com.fivebros.backend.support.ApiIntegrationTest;

/** AUTH-02: tài khoản CUSTOMER luôn có hồ sơ khách hàng, và không đổi qua lại với role nhân viên. */
class CustomerProfileIntegrationTest extends ApiIntegrationTest {

    private Map<String, Object> account(String email, String role, Map<String, Object> customerProfile) {
        Map<String, Object> request = new HashMap<>();
        request.put("email", email);
        request.put("fullName", "Nguyen Van A");
        if (!"CUSTOMER".equals(role)) {
            request.put("password", PASSWORD); // Khách tự đặt mật khẩu qua link kích hoạt.
        }
        request.put("roles", Set.of(role));
        if (customerProfile != null) {
            request.put("customerProfile", customerProfile);
        }
        return request;
    }

    private String create(String token, Map<String, Object> request) throws Exception {
        String response = mvc.perform(post("/api/v1/users")
                        .header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(request)))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return read(response).get("id").asString();
    }

    @Test
    void createsCustomerAccountWithProfileInOneStep() throws Exception {
        String token = login(admin);
        String id = create(
                token,
                account(
                        "khach@example.test",
                        "CUSTOMER",
                        Map.of("displayName", "  HTX Phu Thanh  ", "phone", "0901 234 567")));

        mvc.perform(get("/api/v1/users/" + id).header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roles[0]").value("CUSTOMER"))
                .andExpect(jsonPath("$.customerProfile.displayName").value("HTX Phu Thanh"))
                .andExpect(jsonPath("$.customerProfile.phone").value("0901 234 567"));
        assertThat(customerProfiles.findById(UUID.fromString(id))).isPresent();
    }

    @Test
    void usesFullNameWhenCustomerNameIsLeftBlank() throws Exception {
        String token = login(admin);
        String id = create(token, account("ca-nhan@example.test", "CUSTOMER", Map.of("displayName", " ")));

        CustomerProfile profile = customerProfiles.findById(UUID.fromString(id)).orElseThrow();
        assertThat(profile.getDisplayName()).isEqualTo("Nguyen Van A");
        assertThat(profile.getPhone()).isNull();

        String withoutProfile = create(token, account("khong-ho-so@example.test", "CUSTOMER", null));
        assertThat(customerProfiles.findById(UUID.fromString(withoutProfile)))
                .get()
                .extracting(CustomerProfile::getDisplayName)
                .isEqualTo("Nguyen Van A");
    }

    @Test
    void staffAccountsHaveNoCustomerProfile() throws Exception {
        String token = login(admin);
        mvc.perform(post("/api/v1/users")
                        .header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(account("nhan-vien@example.test", "OPERATOR", Map.of("displayName", "Sai")))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CUSTOMER_PROFILE_NOT_ALLOWED"));
        assertThat(users.findByEmail("nhan-vien@example.test")).isEmpty();

        String id = create(token, account("nhan-vien@example.test", "OPERATOR", null));
        mvc.perform(get("/api/v1/users/" + id).header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.customerProfile").value(nullValue()));
    }

    @Test
    void rejectsInvalidPhoneAndTooLongCustomerName() throws Exception {
        String token = login(admin);
        mvc.perform(post("/api/v1/users")
                        .header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(account("sai-sdt@example.test", "CUSTOMER", Map.of("phone", "goi-toi-nhe")))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mvc.perform(post("/api/v1/users")
                        .header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(
                                account("ten-dai@example.test", "CUSTOMER", Map.of("displayName", "x".repeat(161))))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        assertThat(customerProfiles.count()).isZero();
    }

    @Test
    void customerSeesOwnProfileAfterLogin() throws Exception {
        String token = login(admin);
        String id =
                create(token, account("dang-nhap@example.test", "CUSTOMER", Map.of("displayName", "HTX Binh Minh")));
        String link = mvc.perform(
                        post("/api/v1/users/" + id + "/activation-link").header("Authorization", bearer(token)))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        mvc.perform(post("/api/v1/auth/activate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("token", read(link).get("token").asString(), "password", PASSWORD))))
                .andExpect(status().isNoContent());

        String login = mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("email", "dang-nhap@example.test", "password", PASSWORD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.customerProfile.displayName").value("HTX Binh Minh"))
                .andReturn()
                .getResponse()
                .getContentAsString();
        String customerToken = read(login).get("accessToken").asString();

        mvc.perform(get("/api/v1/auth/me").header("Authorization", bearer(customerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.customerProfile.displayName").value("HTX Binh Minh"));
    }

    @Test
    void adminUpdatesCustomerProfile() throws Exception {
        String token = login(admin);
        String id = create(
                token,
                account("sua-ho-so@example.test", "CUSTOMER", Map.of("displayName", "Ten Cu", "phone", "0901234567")));
        long updatedBefore =
                users.findById(UUID.fromString(id)).orElseThrow().getUpdatedAt().toEpochMilli();

        mvc.perform(put("/api/v1/users/" + id + "/customer-profile")
                        .header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("displayName", "HTX Moi", "phone", ""))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.customerProfile.displayName").value("HTX Moi"))
                .andExpect(jsonPath("$.customerProfile.phone").value(nullValue()));
        assertThat(users.findById(UUID.fromString(id))
                        .orElseThrow()
                        .getUpdatedAt()
                        .toEpochMilli())
                .isGreaterThanOrEqualTo(updatedBefore);

        mvc.perform(put("/api/v1/users/" + id + "/customer-profile")
                        .header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("displayName", " "))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void customerProfileUpdateRejectsStaffAndUnknownAccounts() throws Exception {
        String token = login(admin);
        mvc.perform(put("/api/v1/users/" + operator.getId() + "/customer-profile")
                        .header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("displayName", "Khong Phai Khach"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NOT_A_CUSTOMER"));
        mvc.perform(put("/api/v1/users/" + UUID.randomUUID() + "/customer-profile")
                        .header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("displayName", "Khong Ton Tai"))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("USER_NOT_FOUND"));
    }

    @Test
    void customerAndStaffRolesCannotBeSwapped() throws Exception {
        String token = login(admin);
        String customer = create(token, account("khach-doi@example.test", "CUSTOMER", null));

        mvc.perform(put("/api/v1/users/" + customer + "/roles")
                        .header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("roles", Set.of("OPERATOR")))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CUSTOMER_ROLE_LOCKED"));
        mvc.perform(put("/api/v1/users/" + operator.getId() + "/roles")
                        .header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("roles", Set.of("CUSTOMER")))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CUSTOMER_ROLE_LOCKED"));

        mvc.perform(get("/api/v1/users/" + customer).header("Authorization", bearer(token)))
                .andExpect(jsonPath("$.roles[0]").value("CUSTOMER"))
                .andExpect(jsonPath("$.customerProfile.displayName").value("Nguyen Van A"));
        mvc.perform(get("/api/v1/users/" + operator.getId()).header("Authorization", bearer(token)))
                .andExpect(jsonPath("$.roles[0]").value("OPERATOR"))
                .andExpect(jsonPath("$.customerProfile").value(nullValue()));
    }

    @Test
    void listsCustomersByRoleAndFindsThemByCustomerName() throws Exception {
        String token = login(admin);
        String customer = create(
                token, account("loc-vai-tro@example.test", "CUSTOMER", Map.of("displayName", "HTX Tan Phu Dong")));

        mvc.perform(get("/api/v1/users").param("role", "CUSTOMER").header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].id").value(customer))
                .andExpect(jsonPath("$.items[0].customerProfile.displayName").value("HTX Tan Phu Dong"));
        mvc.perform(get("/api/v1/users").param("role", "OPERATOR").header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].email").value("operator@example.test"));
        mvc.perform(get("/api/v1/users").param("search", "tan phu").header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].id").value(customer));
        mvc.perform(get("/api/v1/users").param("role", "KHONG_CO").header("Authorization", bearer(token)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void onlyAdministratorsManageCustomerProfiles() throws Exception {
        String operatorToken = login(operator);
        mvc.perform(post("/api/v1/users")
                        .header("Authorization", bearer(operatorToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(account("khong-quyen@example.test", "CUSTOMER", null))))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/users/" + admin.getId() + "/customer-profile")
                        .header("Authorization", bearer(operatorToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("displayName", "Khong Quyen"))))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/users/" + admin.getId() + "/customer-profile")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("displayName", "Chua Dang Nhap"))))
                .andExpect(status().isUnauthorized());
        assertThat(customerProfiles.count()).isZero();
    }
}
