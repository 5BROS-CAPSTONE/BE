package com.fivebros.backend.fleet;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

import com.fivebros.backend.support.ApiIntegrationTest;

@TestPropertySource(properties = "app.cors.allowed-origins=https://staff.example.test")
class BatteryCorsIntegrationTest extends ApiIntegrationTest {
    private static final String ORIGIN = "https://staff.example.test";
    private static final String PATH = "/api/v1/drones/{id}/batteries/{batteryId}";
    private static final String DRONE = "00000000-0000-4000-8000-000000000001";
    private static final String BATTERY = "00000000-0000-4000-8000-000000000002";

    @Test
    void allowsDetachPreflightForConfiguredFrontend() throws Exception {
        mvc.perform(options(PATH, DRONE, BATTERY)
                        .param("reason", "Thay pin")
                        .header("Origin", ORIGIN)
                        .header("Access-Control-Request-Method", "DELETE")
                        .header("Access-Control-Request-Headers", "Authorization"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", ORIGIN))
                .andExpect(header().string("Access-Control-Allow-Methods", containsString("DELETE")))
                .andExpect(header().string("Access-Control-Allow-Headers", "Authorization"));
    }

    @Test
    void rejectsDetachPreflightForUntrustedOrigin() throws Exception {
        mvc.perform(options(PATH, DRONE, BATTERY)
                        .header("Origin", "https://other.example.test")
                        .header("Access-Control-Request-Method", "DELETE"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }

    @Test
    void trustedOriginStillNeedsAuthenticationToDetach() throws Exception {
        mvc.perform(delete(PATH, DRONE, BATTERY).header("Origin", ORIGIN)).andExpect(status().isUnauthorized());
    }
}
