package com.fivebros.backend.ticket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;

import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.security.Role;
import com.fivebros.backend.support.ApiIntegrationTest;

/** BR-27: ngày đặt, khung giờ, tổng dung dịch và tổng khối lượng phân của phiếu nhiệm vụ. */
class MissionBookingRulesIntegrationTest extends ApiIntegrationTest {
    @TempDir
    static Path storage;

    @Autowired
    JdbcTemplate db;

    private UserAccount customer;
    private String customerToken;
    private String managerToken;
    private UUID fieldId;
    private UUID missionType;
    private JsonNode ticket;
    private LocalDate day;

    @DynamicPropertySource
    static void attachmentStorage(DynamicPropertyRegistry properties) {
        properties.add("S8_ATTACHMENT_DIRECTORY", () -> storage.toAbsolutePath().toString());
    }

    @BeforeEach
    void prepare() throws Exception {
        customer = user("customer", Role.CUSTOMER);
        UserAccount manager = user("manager", Role.MANAGER);
        customerToken = login(customer);
        managerToken = login(manager);
        day = LocalDate.now(clock.withZone(MissionSlot.ZONE)).plusDays(1);
        fieldId = UUID.randomUUID();
        missionType = UUID.randomUUID();
        ticket = parse(send(
                        post("/api/v1/tickets"),
                        customerToken,
                        Map.of("kind", "MISSION_REQUEST", "title", "Spray request"))
                .andExpect(status().isCreated()));
        db.update("""
                INSERT INTO public.fields
                    (id, customer_id, name, boundary_source, declared_area_m2, area_source,
                     created_by, updated_by, created_at, updated_at, verified_at)
                VALUES (?, ?, 'Field', 'NONE', 100, 'MANUAL', ?, ?, now(), now(), now())
                """, fieldId, customer.getId(), manager.getId(), manager.getId());
        db.update("""
                INSERT INTO public.mission_types
                    (id, code, name, required_field_schema, operating_parameters, is_active)
                VALUES (?, 'S8_BOOKING', 'Spray', '{"required":["sprayVolumeL"]}', '{}', true)
                """, missionType);
    }

    @AfterEach
    void cleanUp() {
        clearAuditEvents();
        UUID id = UUID.fromString(ticket.get("id").asString());
        db.update("""
                DELETE FROM public.ticket_attachments WHERE message_id IN
                    (SELECT id FROM public.ticket_messages WHERE ticket_id = ?)
                """, id);
        for (String table : List.of(
                "customer_notifications",
                "internal_notifications",
                "ticket_events",
                "ticket_messages",
                "ticket_requirement_revisions")) {
            db.update("DELETE FROM public." + table + " WHERE ticket_id = ?", id);
        }
        db.update("DELETE FROM public.tickets WHERE id = ?", id);
        db.update("DELETE FROM public.fields WHERE id = ?", fieldId);
        db.update("DELETE FROM public.mission_types WHERE id = ?", missionType);
        db.update("DELETE FROM public.customer_profiles WHERE user_id = ?", customer.getId());
    }

    @Test
    void submissionNeedsAnUpcomingDayAndExactlyOneSlot() throws Exception {
        Instant six = MissionSlot.MORNING.startsAt(day);
        Instant eleven = MissionSlot.MORNING.endsAt(day);
        refused(mission(six, null, 10), "INVALID_TICKET_REQUIREMENTS");
        refused(mission(six.plusSeconds(3600), eleven, 10), "INVALID_TIME_SLOT");
        refused(mission(six, MissionSlot.AFTERNOON.endsAt(day), 10), "INVALID_TIME_SLOT");
        refused(mission(six, MissionSlot.MORNING.endsAt(day.plusDays(1)), 10), "INVALID_TIME_SLOT");
        refused(mission(MissionSlot.MORNING, day.minusDays(2), 10), "MISSION_DATE_IN_PAST");
        save(mission(MissionSlot.AFTERNOON, day, 10));
        act(customerToken, "SUBMIT", Map.of());
        assertThat(ticket.get("status").asString()).isEqualTo("SUBMITTED");
    }

    @Test
    void amountsMustBeNumbersAboveZero() throws Exception {
        for (Object amount : new Object[] {0, -5, "10"}) {
            refused(mission(MissionSlot.MORNING, day, amount), "INVALID_TICKET_REQUIREMENTS");
        }
        refused(mission(MissionSlot.MORNING, day, null), "INVALID_TICKET_REQUIREMENTS");
        Map<String, Object> fertilizer = mission(MissionSlot.MORNING, day, 10);
        fertilizer.put("parameters", Map.of("sprayVolumeL", 10, "fertilizerMassKg", 0));
        refused(fertilizer, "INVALID_TICKET_REQUIREMENTS");
        save(mission(MissionSlot.MORNING, day, 0.5));
        act(customerToken, "SUBMIT", Map.of());
    }

    @Test
    void wateringTypeNeedsAWaterVolumeAboveZero() throws Exception {
        db.update(
                "UPDATE public.mission_types SET required_field_schema = '{\"required\":[\"waterVolumeL\"]}' WHERE id = ?",
                missionType);
        Map<String, Object> watering = mission(MissionSlot.MORNING, day, null);
        refused(watering, "INVALID_TICKET_REQUIREMENTS");
        for (Object amount : new Object[] {0, -5, "10"}) {
            watering.put("parameters", Map.of("waterVolumeL", amount));
            refused(watering, "INVALID_TICKET_REQUIREMENTS");
        }
        watering.put("parameters", Map.of("waterVolumeL", 200));
        save(watering);
        act(customerToken, "SUBMIT", Map.of());
    }

    @Test
    void aTicketKeepsItsDayWhileWaitingButCannotMoveToAPastOne() throws Exception {
        save(mission(MissionSlot.MORNING, day, 10));
        act(customerToken, "SUBMIT", Map.of());
        // Phiếu chờ quá ngày đã đặt: giữ ngày cũ thì vẫn xử lý tiếp, đổi sang một ngày đã qua khác thì không.
        LocalDate booked = day.minusDays(2);
        db.update(
                """
                UPDATE public.ticket_requirement_revisions SET requested_start_at = ?, requested_end_at = ?
                WHERE ticket_id = ?
                """,
                java.sql.Timestamp.from(MissionSlot.MORNING.startsAt(booked)),
                java.sql.Timestamp.from(MissionSlot.MORNING.endsAt(booked)),
                UUID.fromString(ticket.get("id").asString()));
        act(managerToken, "START_REVIEW", Map.of());
        act(managerToken, "REQUEST_INFORMATION", Map.of("content", "Which gate?"));
        draft(mission(MissionSlot.MORNING, booked.minusDays(1), 10))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MISSION_DATE_IN_PAST"));
        save(mission(MissionSlot.AFTERNOON, booked, 10));
        act(customerToken, "PROVIDE_INFORMATION", Map.of("content", "The north gate"));
        act(managerToken, "START_REVIEW", Map.of());
        act(managerToken, "ACCEPT", Map.of());

        Map<String, Object> earlier =
                Map.of("reason", "Rain", "mission", mission(MissionSlot.MORNING, booked.minusDays(1), 10));
        action(managerToken, "PROPOSE_CHANGE", earlier)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MISSION_DATE_IN_PAST"));
        act(
                managerToken,
                "PROPOSE_CHANGE",
                Map.of("reason", "Rain", "mission", mission(MissionSlot.MORNING, booked, 10)));
        act(customerToken, "ACCEPT_CHANGE", Map.of("revisionNo", 2));
        assertThat(ticket.get("status").asString()).isEqualTo("IN_PROGRESS");
    }

    @Test
    void customersAskForAnotherDayOrSlotWhenRefusingAProposal() throws Exception {
        save(mission(MissionSlot.MORNING, day, 10));
        act(customerToken, "SUBMIT", Map.of());
        act(managerToken, "START_REVIEW", Map.of());
        act(managerToken, "ACCEPT", Map.of());
        act(
                managerToken,
                "PROPOSE_CHANGE",
                Map.of("reason", "Rain", "mission", mission(MissionSlot.AFTERNOON, day, 10)));
        action(customerToken, "REQUEST_CHANGES", Map.of("revisionNo", 2, "reason", "Busy"))
                .andExpect(status().isBadRequest());
        action(
                        customerToken,
                        "REQUEST_CHANGES",
                        Map.of("revisionNo", 2, "reason", "Busy", "requestedDate", day.minusDays(2)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MISSION_DATE_IN_PAST"));
        act(
                customerToken,
                "REQUEST_CHANGES",
                Map.of(
                        "revisionNo",
                        2,
                        "reason",
                        "Busy",
                        "requestedDate",
                        day.plusDays(3),
                        "requestedSlot",
                        "MORNING"));
        mvc.perform(get(path() + "/history").header("Authorization", bearer(managerToken)))
                .andExpect(jsonPath("$[?(@.type == 'REQUEST_CHANGES')].details.requestedDate")
                        .value(day.plusDays(3).toString()))
                .andExpect(jsonPath("$[?(@.type == 'REQUEST_CHANGES')].details.requestedSlot")
                        .value("MORNING"));
    }

    @Test
    void changingOnlyTheSlotOfTodayStillFollowsTheCutoff() throws Exception {
        LocalDate today = day.minusDays(1);
        save(mission(MissionSlot.MORNING, day, 10));
        act(customerToken, "SUBMIT", Map.of());
        act(managerToken, "START_REVIEW", Map.of());
        act(managerToken, "ACCEPT", Map.of());
        act(
                managerToken,
                "PROPOSE_CHANGE",
                Map.of("reason", "Rain", "mission", mission(MissionSlot.AFTERNOON, day, 10)));
        db.update(
                "UPDATE public.ticket_requirement_revisions SET requested_start_at = ?, requested_end_at = ? WHERE ticket_id = ?",
                java.sql.Timestamp.from(MissionSlot.AFTERNOON.startsAt(today)),
                java.sql.Timestamp.from(MissionSlot.AFTERNOON.endsAt(today)),
                UUID.fromString(ticket.get("id").asString()));
        // Kết quả tùy giờ chạy test: trước 07:30 còn nhận ca sáng, sau đó thì không.
        boolean open = clock.instant()
                .isBefore(today.atTime(7, 30).atZone(MissionSlot.ZONE).toInstant());
        var response = action(
                customerToken,
                "REQUEST_CHANGES",
                Map.of("revisionNo", 2, "reason", "Busy", "requestedSlot", "MORNING"));
        if (open) response.andExpect(status().isOk());
        else
            response.andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("MISSION_DATE_IN_PAST"));
    }

    @Test
    void largePdfsFollowTheAdminLimitWhileImagesStopAtTenMegabytes() throws Exception {
        String large = "x".repeat(11_000_000);
        upload(customerToken, "%PDF-1.7 " + large).andExpect(status().isCreated());
        mvc.perform(post(path() + "/attachments")
                        .param("version", ticket.get("version").asString())
                        .param("fileName", "photo.png")
                        .header("Authorization", bearer(customerToken))
                        .contentType(MediaType.IMAGE_PNG)
                        .content(("\u0089PNG\r\n\u001a\n" + large)
                                .getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)))
                .andExpect(status().is(413));
    }

    @Test
    void customersAttachDocumentsToAMissionTicketOnlyWhileTheyHoldIt() throws Exception {
        String file = parse(upload(customerToken, "%PDF-1.7 map").andExpect(status().isCreated()))
                .get("id")
                .asString();
        upload(customerToken, "not a PDF").andExpect(status().isBadRequest());
        upload(managerToken, "%PDF-1.7 map").andExpect(status().isForbidden());
        upload(login(user("stranger", Role.CUSTOMER)), "%PDF-1.7 map").andExpect(status().isNotFound());
        String unused = parse(upload(customerToken, "%PDF-1.7 old").andExpect(status().isCreated()))
                .get("id")
                .asString();
        mvc.perform(post(path() + "/attachments/" + unused + "/remove")
                        .param("version", ticket.get("version").asString())
                        .header("Authorization", bearer(customerToken)))
                .andExpect(status().isNoContent());

        save(mission(MissionSlot.MORNING, day, 10));
        act(customerToken, "SUBMIT", Map.of());
        upload(customerToken, "%PDF-1.7 late").andExpect(status().isForbidden());
        mvc.perform(get(path() + "/attachments/" + file).header("Authorization", bearer(managerToken)))
                .andExpect(status().isOk())
                .andExpect(content().bytes("%PDF-1.7 map".getBytes()));
        JsonNode listed = parse(mvc.perform(get(path() + "/attachments").header("Authorization", bearer(managerToken)))
                .andExpect(status().isOk()));
        assertThat(listed).hasSize(2);
        assertThat(listed.get(1).get("removed").asBoolean()).isTrue();

        act(managerToken, "START_REVIEW", Map.of());
        act(managerToken, "REQUEST_INFORMATION", Map.of("content", "Send a map"));
        upload(customerToken, "%PDF-1.7 new map").andExpect(status().isCreated());
    }

    private ResultActions upload(String token, String content) throws Exception {
        return mvc.perform(post(path() + "/attachments")
                .param("version", ticket.get("version").asString())
                .param("fileName", "map.pdf")
                .header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_PDF)
                .content(content));
    }

    private void refused(Map<String, Object> mission, String code) throws Exception {
        save(mission);
        action(customerToken, "SUBMIT", Map.of())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(code));
    }

    private Map<String, Object> mission(MissionSlot slot, LocalDate day, Object litres) {
        return mission(slot.startsAt(day), slot.endsAt(day), litres);
    }

    private Map<String, Object> mission(Instant start, Instant end, Object litres) {
        Map<String, Object> mission = new HashMap<>(Map.of(
                "fieldId",
                fieldId,
                "missionTypeId",
                missionType,
                "objective",
                "Spray crop",
                "requestedStartAt",
                start));
        if (end != null) mission.put("requestedEndAt", end);
        mission.put("parameters", litres == null ? Map.of() : Map.of("sprayVolumeL", litres));
        return mission;
    }

    private void save(Map<String, Object> mission) throws Exception {
        ticket = parse(draft(mission).andExpect(status().isOk()));
    }

    private ResultActions draft(Map<String, Object> mission) throws Exception {
        return send(
                put(path() + "/draft"),
                customerToken,
                Map.of("version", ticket.get("version").asLong(), "title", "Spray request", "mission", mission));
    }

    private void act(String token, String action, Map<String, Object> extra) throws Exception {
        ticket = parse(action(token, action, extra).andExpect(status().isOk()));
    }

    private ResultActions action(String token, String action, Map<String, Object> extra) throws Exception {
        Map<String, Object> request = new HashMap<>(extra);
        request.put("action", action);
        request.put("version", ticket.get("version").asLong());
        return send(post(path() + "/actions"), token, request);
    }

    private ResultActions send(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
            String token,
            Object content)
            throws Exception {
        return mvc.perform(request.header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(content)));
    }

    private UserAccount user(String name, Role role) {
        return users.saveAndFlush(new UserAccount(
                name + "@s8-booking.test", name, admin.getPasswordHash(), Set.of(role), clock.instant()));
    }

    private JsonNode parse(ResultActions response) throws Exception {
        return read(response.andReturn().getResponse().getContentAsString());
    }

    private String path() {
        return "/api/v1/tickets/" + ticket.get("id").asString();
    }
}
