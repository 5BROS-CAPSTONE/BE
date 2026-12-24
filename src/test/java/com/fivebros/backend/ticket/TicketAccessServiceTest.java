package com.fivebros.backend.ticket;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Set;
import java.util.UUID;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.DefaultTransactionDefinition;

import com.fivebros.backend.account.AccountStatus;
import com.fivebros.backend.account.CustomerProfile;
import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.common.error.ApiException;
import com.fivebros.backend.security.Role;
import com.fivebros.backend.support.ApiIntegrationTest;

/** Mỗi case chạy trong một transaction rồi rollback, nên không phải tự dọn các bảng kế hoạch bay. */
class TicketAccessServiceTest extends ApiIntegrationTest {

    @Autowired
    TicketAccessService access;

    @Autowired
    JdbcTemplate db;

    @Autowired
    PlatformTransactionManager transactions;

    private TransactionStatus transaction;
    private UUID owner;
    private UUID otherCustomer;
    private UUID assigned;
    private UUID otherManager;

    @BeforeEach
    void prepareActors() {
        // Mở sau prepareAccounts() của lớp cha: phần dọn tài khoản ở đó phải commit trước.
        transaction = transactions.getTransaction(new DefaultTransactionDefinition());
        owner = customer("owner");
        otherCustomer = customer("other-customer");
        assigned = account("assigned", Role.MANAGER).getId();
        otherManager = account("other-manager", Role.MANAGER).getId();
    }

    @AfterEach
    void rollBack() {
        transactions.rollback(transaction);
    }

    @Test
    void customersSeeAndActOnTheirOwnTicketsOnly() {
        UUID ticket = ticket("IN_PROGRESS", assigned);

        allowed(() -> access.requireView(owner, ticket));
        allowed(() -> access.requireOwner(owner, ticket));
        rejected(HttpStatus.FORBIDDEN, "TICKET_NOT_ASSIGNED", () -> access.requireProcess(owner, ticket));
        notFound(() -> access.requireView(otherCustomer, ticket));
        notFound(() -> access.requireOwner(otherCustomer, ticket));
        notFound(() -> access.requireView(owner, UUID.randomUUID()));
    }

    @Test
    void onlyTheAssignedManagerProcessesATicketWhileOthersCanStillOpenIt() {
        UUID ticket = ticket("IN_PROGRESS", assigned);

        allowed(() -> access.requireProcess(assigned, ticket));
        allowed(() -> access.requireView(otherManager, ticket));
        rejected(HttpStatus.FORBIDDEN, "TICKET_NOT_ASSIGNED", () -> access.requireProcess(otherManager, ticket));
        rejected(HttpStatus.FORBIDDEN, "TICKET_NOT_OWNED", () -> access.requireOwner(assigned, ticket));
        allowed(() -> access.requireView(admin.getId(), ticket));
        rejected(HttpStatus.FORBIDDEN, "TICKET_NOT_ASSIGNED", () -> access.requireProcess(admin.getId(), ticket));
    }

    @Test
    void handingATicketOverMovesTheRightToProcessIt() {
        UUID ticket = ticket("IN_PROGRESS", assigned);
        db.update("UPDATE public.tickets SET current_assignee_id = ? WHERE id = ?", otherManager, ticket);

        allowed(() -> access.requireProcess(otherManager, ticket));
        allowed(() -> access.requireView(assigned, ticket));
        rejected(HttpStatus.FORBIDDEN, "TICKET_NOT_ASSIGNED", () -> access.requireProcess(assigned, ticket));

        UUID waiting = ticket("NEEDS_INFO", assigned);
        db.update("UPDATE public.tickets SET current_assignee_id = ? WHERE id = ?", owner, waiting);
        rejected(HttpStatus.FORBIDDEN, "TICKET_NOT_ASSIGNED", () -> access.requireProcess(assigned, waiting));
    }

    @Test
    void anyManagerCanPickUpASubmittedTicketButNobodySeesTheCustomersDraft() {
        UUID submitted = ticket("SUBMITTED", null);
        UUID draft = ticket("DRAFT", null);

        allowed(() -> access.requireProcess(assigned, submitted));
        allowed(() -> access.requireProcess(otherManager, submitted));
        allowed(() -> access.requireOwner(owner, draft));
        notFound(() -> access.requireView(assigned, draft));
        notFound(() -> access.requireView(admin.getId(), draft));
    }

    @Test
    void onlyTheOperatorOfTheLatestPlanWorksOnTheRecord() {
        UUID ticket = ticket("IN_PROGRESS", assigned);
        UUID previous = operator.getId();
        UUID current = account("current-operator", Role.OPERATOR).getId();
        UUID record = UUID.randomUUID();
        plan(ticket, record, previous, current);

        allowed(() -> access.requireRecordOperator(current, record));
        allowed(() -> access.requireView(current, ticket));
        rejected(HttpStatus.FORBIDDEN, "RECORD_NOT_ASSIGNED", () -> access.requireRecordOperator(previous, record));
        notFound(() -> access.requireView(previous, ticket));
        rejected(HttpStatus.FORBIDDEN, "RECORD_NOT_ASSIGNED", () -> access.requireRecordOperator(assigned, record));
        rejected(
                HttpStatus.FORBIDDEN,
                "RECORD_NOT_ASSIGNED",
                () -> access.requireRecordOperator(current, UUID.randomUUID()));
    }

    @Test
    void rolesOutsideTheTicketFlowAndLockedAccountsAreRejected() {
        UUID ticket = ticket("IN_PROGRESS", assigned);
        notFound(() -> access.requireView(account("expert", Role.EXPERT).getId(), ticket));
        notFound(() -> access.requireView(account("technician", Role.TECHNICIAN).getId(), ticket));

        UserAccount locked = users.findById(assigned).orElseThrow();
        locked.changeStatus(AccountStatus.DISABLED, clock.instant());
        users.saveAndFlush(locked);
        rejected(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", () -> access.requireView(assigned, ticket));
    }

    private static void allowed(ThrowingCallable call) {
        assertThatCode(call).doesNotThrowAnyException();
    }

    private static void notFound(ThrowingCallable call) {
        rejected(HttpStatus.NOT_FOUND, "TICKET_NOT_FOUND", call);
    }

    private static void rejected(HttpStatus status, String code, ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(ApiException.class, failure -> org.assertj.core.api.Assertions.assertThat(
                                failure.status() + " " + failure.code())
                        .isEqualTo(status + " " + code));
    }

    private UserAccount account(String name, Role role) {
        return users.saveAndFlush(
                new UserAccount(name + "@example.test", name, admin.getPasswordHash(), Set.of(role), clock.instant()));
    }

    private UUID customer(String name) {
        UUID id = account(name, Role.CUSTOMER).getId();
        customerProfiles.saveAndFlush(new CustomerProfile(id, name, null, clock.instant()));
        return id;
    }

    private UUID ticket(String status, UUID manager) {
        UUID id = UUID.randomUUID();
        db.update("""
                INSERT INTO public.tickets
                    (id, code, title, created_by, customer_id, assigned_manager_id, current_assignee_id, status,
                     created_at, updated_at, ticket_type, source)
                VALUES (?, ?, 'Test ticket', ?, ?, ?, ?, ?, now(), now(), 'MISSION_REQUEST', 'CUSTOMER')
                """, id, "T-" + id, owner, owner, manager, manager, status);
        return id;
    }

    /** Lượt bay có hai phiên bản kế hoạch: bản 1 giao cho previous, bản 2 đổi sang current. */
    private void plan(UUID ticket, UUID record, UUID previous, UUID current) {
        UUID by = assigned;
        UUID id = UUID.randomUUID();
        db.update("""
                INSERT INTO public.ticket_requirement_revisions
                    (ticket_id, revision_no, terms_snapshot, proposed_by, proposed_at, revision_status)
                VALUES (?, 1, '{}', ?, now(), 'APPLIED')
                """, ticket, by);
        db.update("""
                INSERT INTO public.flight_records (id, ticket_id, attempt_no, status, created_at, created_by)
                VALUES (?, ?, 1, 'PLANNED', now(), ?)
                """, record, ticket, by);
        db.update("""
                INSERT INTO public.uav_profiles
                    (id, manufacturer, model_name, identity_key, created_by, updated_by, created_at, updated_at)
                VALUES (?, 'Maker', 'Model', 'maker:model', ?, ?, now(), now())
                """, id, by, by);
        db.update("""
                INSERT INTO public.drones
                    (id, serial, serial_key, name, uav_profile_id, status, created_by, updated_by, created_at, updated_at)
                VALUES (?, 'SERIAL', 'serial', 'Drone', ?, 'AVAILABLE', ?, ?, now(), now())
                """, id, id, by, by);
        db.update("""
                INSERT INTO public.operating_config_versions
                    (id, version_no, weather_ttl_minutes, soc_ttl_minutes, soh_max_age_days,
                     operating_parameters, created_by, created_at)
                VALUES (?, 1, 30, 30, 30, '{}', ?, now())
                """, id, by);
        db.update("""
                INSERT INTO public.planning_runs
                    (id, ticket_id, requirement_revision_no, operating_config_id, requested_by, target_date,
                     departure_mode, takeoff_geojson, landing_geojson, status, created_at)
                VALUES (?, ?, 1, ?, ?, CURRENT_DATE, 'ON_SITE', '{}', '{}', 'ACCEPTED', now())
                """, id, ticket, id, by);
        db.update("""
                INSERT INTO public.planning_time_options (id, planning_run_id, starts_at, ends_at, estimate_basis)
                VALUES (?, ?, now(), now() + INTERVAL '1 hour', '{}')
                """, id, id);
        db.update("""
                INSERT INTO public.planning_drone_options (id, time_option_id, drone_id, is_available, evaluated_at)
                VALUES (?, ?, ?, true, now())
                """, id, id, id);
        int version = 1;
        for (UUID pilot : new UUID[] {previous, current}) {
            UUID option = UUID.randomUUID();
            db.update("""
                    INSERT INTO public.planning_operator_options
                        (id, time_option_id, operator_id, is_eligible, is_available, evaluated_at)
                    VALUES (?, ?, ?, true, true, now())
                    """, option, id, pilot);
            db.update("""
                    INSERT INTO public.flight_plan_versions
                        (record_id, plan_version, ticket_id, requirement_revision_no, drone_id, planned_by,
                         save_request_id, planned_start_at, planned_end_at, departure_mode, takeoff_geojson,
                         landing_geojson, work_area_geojson, created_at, planning_run_id, time_option_id,
                         drone_option_id, operator_id, operator_option_id, resource_checked_at, resource_check_snapshot)
                    VALUES (?, ?, ?, 1, ?, ?, gen_random_uuid(), now(), now() + INTERVAL '1 hour', 'ON_SITE', '{}',
                            '{}', '{}', now(), ?, ?, ?, ?, ?, now(), '{}')
                    """, record, version++, ticket, id, by, id, id, id, pilot, option);
        }
    }
}
