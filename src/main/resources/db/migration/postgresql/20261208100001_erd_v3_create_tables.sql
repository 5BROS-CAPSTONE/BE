-- ERD V3 (5BROS_ERD_V3.drawio): tạo các bảng mới cho ticket, kế hoạch bay, nguồn lực, DSS,
-- phê duyệt và sau bay. Chỉ chạy trên PostgreSQL (Supabase) vì dùng JSONB và TSTZRANGE mà H2 không có.
--
-- Các cột ERD ghi kiểu enum (ticket_status, mission_status, ...) tạm để VARCHAR(32) giống quy ước
-- hiện có (drones.status, user_accounts.status): ERD chưa liệt kê giá trị nên chưa thêm CHECK.
-- Khoá ngoại được thêm ở cuối file vì có phụ thuộc vòng (planning_runs <-> planning_time_options).

CREATE TABLE public.customer_profiles (
    user_id UUID PRIMARY KEY,
    display_name TEXT NOT NULL,
    phone TEXT,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE public.farm_assignments (
    id UUID PRIMARY KEY,
    farm_id UUID NOT NULL,
    customer_id UUID NOT NULL,
    assigned_by UUID NOT NULL,
    assigned_at TIMESTAMP WITH TIME ZONE NOT NULL,
    ended_at TIMESTAMP WITH TIME ZONE,
    reason TEXT NOT NULL
);

CREATE TABLE public.audit_events (
    id UUID PRIMARY KEY,
    actor_id UUID,
    ticket_id UUID,
    entity_type TEXT NOT NULL,
    entity_key TEXT NOT NULL,
    action_code TEXT NOT NULL,
    before_data JSONB,
    after_data JSONB,
    reason TEXT,
    occurred_at TIMESTAMP WITH TIME ZONE NOT NULL,
    operation_id UUID
);

CREATE TABLE public.tickets (
    id UUID PRIMARY KEY,
    code TEXT NOT NULL UNIQUE,
    created_by UUID NOT NULL,
    status VARCHAR(32) NOT NULL, -- enum ticket_status
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    closed_at TIMESTAMP WITH TIME ZONE,
    ticket_type VARCHAR(32) NOT NULL, -- enum ticket_kind
    source VARCHAR(32) NOT NULL, -- enum ticket_source
    customer_id UUID,
    assigned_manager_id UUID,
    mission_type_id UUID,
    mission_status VARCHAR(32), -- enum mission_status
    resolution_outcome VARCHAR(32), -- enum ticket_outcome
    resolution_reason TEXT,
    submit_request_id UUID UNIQUE,
    submitted_at TIMESTAMP WITH TIME ZONE,
    accepted_at TIMESTAMP WITH TIME ZONE,
    resolved_by UUID,
    resolved_at TIMESTAMP WITH TIME ZONE,
    accepted_by UUID,
    closed_by UUID,
    resolved_work_scope_geojson JSONB,
    remaining_scope_geojson_at_resolution JSONB
);

CREATE TABLE public.ticket_requirement_revisions (
    ticket_id UUID NOT NULL,
    revision_no INTEGER NOT NULL,
    terms_snapshot JSONB NOT NULL,
    proposed_by UUID NOT NULL,
    proposed_at TIMESTAMP WITH TIME ZONE NOT NULL,
    customer_response TEXT,
    response_evidence TEXT,
    responded_at TIMESTAMP WITH TIME ZONE,
    revision_status TEXT NOT NULL,
    field_id UUID,
    mission_type_id UUID,
    objective TEXT,
    target_area_geojson JSONB,
    payload_kg NUMERIC,
    requested_start_at TIMESTAMP WITH TIME ZONE,
    requested_end_at TIMESTAMP WITH TIME ZONE,
    confirmed_by UUID,
    applied_by UUID,
    applied_at TIMESTAMP WITH TIME ZONE,
    change_reason TEXT,
    target_area_m2 NUMERIC,
    submitted_for_confirmation_at TIMESTAMP WITH TIME ZONE,
    confirmation_requested_by UUID,
    CONSTRAINT pk_ticket_requirement_revisions PRIMARY KEY (ticket_id, revision_no)
);

CREATE TABLE public.flight_records (
    id UUID PRIMARY KEY,
    ticket_id UUID NOT NULL,
    attempt_no INTEGER NOT NULL,
    previous_record_id UUID,
    status VARCHAR(32) NOT NULL, -- enum flight_record_status
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_flight_records_1 UNIQUE (ticket_id, id)
);

CREATE TABLE public.flight_stations (
    id UUID PRIMARY KEY,
    name TEXT NOT NULL,
    location_geojson JSONB NOT NULL,
    active BOOLEAN NOT NULL
);

CREATE TABLE public.flight_plan_versions (
    record_id UUID NOT NULL,
    plan_version INTEGER NOT NULL,
    ticket_id UUID NOT NULL,
    requirement_revision_no INTEGER NOT NULL,
    drone_id UUID NOT NULL,
    station_id UUID,
    planned_by UUID NOT NULL,
    save_request_id UUID NOT NULL UNIQUE,
    planned_start_at TIMESTAMP WITH TIME ZONE NOT NULL,
    planned_end_at TIMESTAMP WITH TIME ZONE NOT NULL,
    departure_mode TEXT NOT NULL,
    takeoff_geojson JSONB NOT NULL,
    landing_geojson JSONB NOT NULL,
    work_area_geojson JSONB NOT NULL,
    plan_estimates JSONB,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    planning_run_id UUID NOT NULL,
    time_option_id UUID NOT NULL,
    drone_option_id UUID NOT NULL,
    estimated_duration_seconds INTEGER,
    estimated_distance_m NUMERIC,
    estimated_energy_wh NUMERIC,
    reserve_energy_wh NUMERIC,
    payload_kg NUMERIC,
    plan_change_reason TEXT,
    operator_id UUID NOT NULL,
    operator_option_id UUID NOT NULL,
    estimated_sortie_count INTEGER,
    estimated_battery_swap_count INTEGER,
    work_area_m2 NUMERIC,
    estimation_method TEXT,
    resource_checked_at TIMESTAMP WITH TIME ZONE NOT NULL,
    resource_check_snapshot JSONB NOT NULL,
    CONSTRAINT pk_flight_plan_versions PRIMARY KEY (record_id, plan_version),
    CONSTRAINT uq_flight_plan_versions_1 UNIQUE (record_id, plan_version, drone_id),
    CONSTRAINT uq_flight_plan_versions_2 UNIQUE (record_id, plan_version, operator_id)
);

CREATE TABLE public.ticket_events (
    id UUID PRIMARY KEY,
    ticket_id UUID NOT NULL,
    record_id UUID,
    actor_id UUID,
    event_type TEXT NOT NULL,
    reason TEXT,
    payload JSONB,
    occurred_at TIMESTAMP WITH TIME ZONE NOT NULL,
    assessment_id UUID,
    customer_visible BOOLEAN NOT NULL
);

CREATE TABLE public.field_requests (
    ticket_id UUID PRIMARY KEY,
    farm_id UUID NOT NULL,
    proposed_name TEXT,
    proposed_address TEXT,
    proposed_boundary_geojson JSONB,
    proposed_area_m2 NUMERIC,
    created_field_id UUID UNIQUE,
    verified_by UUID,
    verified_at TIMESTAMP WITH TIME ZONE,
    proposed_latitude DOUBLE PRECISION,
    proposed_longitude DOUBLE PRECISION,
    verification_notes TEXT
);

CREATE TABLE public.ticket_messages (
    id UUID PRIMARY KEY,
    ticket_id UUID NOT NULL,
    author_id UUID,
    author_kind TEXT NOT NULL,
    visibility TEXT NOT NULL,
    body TEXT NOT NULL,
    extracted_values JSONB,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE public.ticket_attachments (
    id UUID PRIMARY KEY,
    message_id UUID NOT NULL,
    storage_key TEXT NOT NULL UNIQUE,
    file_name TEXT NOT NULL,
    mime_type TEXT,
    size_bytes BIGINT,
    uploaded_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE public.ticket_cancellation_requests (
    id UUID PRIMARY KEY,
    ticket_id UUID NOT NULL,
    requested_by UUID NOT NULL,
    reason TEXT NOT NULL,
    requested_at TIMESTAMP WITH TIME ZONE NOT NULL,
    decision TEXT,
    decided_by UUID,
    decided_at TIMESTAMP WITH TIME ZONE,
    decision_reason TEXT
);

CREATE TABLE public.customer_notifications (
    id UUID PRIMARY KEY,
    ticket_id UUID NOT NULL,
    recipient_id UUID NOT NULL,
    event_code TEXT NOT NULL,
    deduplication_key TEXT NOT NULL UNIQUE,
    delivery_status TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    sent_at TIMESTAMP WITH TIME ZONE,
    read_at TIMESTAMP WITH TIME ZONE,
    delivery_attempt_count INTEGER NOT NULL,
    last_delivery_attempt_at TIMESTAMP WITH TIME ZONE,
    last_delivery_error_code TEXT
);

CREATE TABLE public.ticket_record_publications (
    id UUID PRIMARY KEY,
    record_id UUID NOT NULL,
    plan_version INTEGER NOT NULL,
    published_by UUID NOT NULL,
    published_at TIMESTAMP WITH TIME ZONE NOT NULL,
    withdrawn_at TIMESTAMP WITH TIME ZONE,
    public_summary TEXT,
    share_flight_result BOOLEAN NOT NULL
);

CREATE TABLE public.planning_runs (
    id UUID PRIMARY KEY,
    ticket_id UUID NOT NULL,
    existing_record_id UUID,
    requirement_revision_no INTEGER NOT NULL,
    operating_config_id UUID NOT NULL,
    requested_by UUID NOT NULL,
    target_date DATE NOT NULL,
    departure_mode TEXT NOT NULL,
    station_id UUID,
    takeoff_geojson JSONB NOT NULL,
    landing_geojson JSONB NOT NULL,
    status TEXT NOT NULL,
    reason TEXT,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    selected_time_option_id UUID,
    accepted_drone_option_id UUID,
    accepted_operator_option_id UUID,
    accepted_by UUID,
    accepted_at TIMESTAMP WITH TIME ZONE,
    CONSTRAINT uq_planning_runs_1 UNIQUE (ticket_id, id)
);

CREATE TABLE public.planning_time_options (
    id UUID PRIMARY KEY,
    planning_run_id UUID NOT NULL,
    starts_at TIMESTAMP WITH TIME ZONE NOT NULL,
    ends_at TIMESTAMP WITH TIME ZONE NOT NULL,
    valid_until TIMESTAMP WITH TIME ZONE,
    estimate_basis JSONB NOT NULL,
    weather_observation_id UUID,
    estimated_duration_seconds INTEGER,
    CONSTRAINT uq_planning_time_options_1 UNIQUE (planning_run_id, id)
);

CREATE TABLE public.planning_drone_options (
    id UUID PRIMARY KEY,
    time_option_id UUID NOT NULL,
    drone_id UUID NOT NULL,
    is_available BOOLEAN NOT NULL,
    unavailable_reason TEXT,
    ready_at TIMESTAMP WITH TIME ZONE,
    forecast_basis JSONB,
    rank_no INTEGER,
    evaluated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    unavailable_reason_code TEXT,
    availability_checks JSONB,
    CONSTRAINT uq_planning_drone_options_1 UNIQUE (time_option_id, drone_id, id),
    CONSTRAINT uq_planning_drone_options_2 UNIQUE (time_option_id, id)
);

CREATE TABLE public.flight_plan_segments (
    record_id UUID NOT NULL,
    plan_version INTEGER NOT NULL,
    segment_no INTEGER NOT NULL,
    segment_type TEXT NOT NULL,
    distance_m NUMERIC NOT NULL,
    duration_seconds INTEGER NOT NULL,
    energy_wh NUMERIC,
    estimate_source TEXT,
    CONSTRAINT pk_flight_plan_segments PRIMARY KEY (record_id, plan_version, segment_no)
);

CREATE TABLE public.planning_operator_options (
    id UUID PRIMARY KEY,
    time_option_id UUID NOT NULL,
    operator_id UUID NOT NULL,
    is_eligible BOOLEAN NOT NULL,
    is_available BOOLEAN NOT NULL,
    unavailable_reason_code TEXT,
    unavailable_reason TEXT,
    evaluated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    eligibility_basis JSONB,
    CONSTRAINT uq_planning_operator_options_1 UNIQUE (time_option_id, id),
    CONSTRAINT uq_planning_operator_options_2 UNIQUE (time_option_id, operator_id, id)
);

CREATE TABLE public.batteries (
    id UUID PRIMARY KEY,
    serial_number TEXT NOT NULL UNIQUE,
    nominal_capacity_ah NUMERIC NOT NULL,
    status TEXT NOT NULL,
    external_source_key TEXT,
    deactivated_at TIMESTAMP WITH TIME ZONE
);

CREATE TABLE public.drone_battery_installations (
    id UUID PRIMARY KEY,
    drone_id UUID NOT NULL,
    battery_id UUID NOT NULL,
    slot_no INTEGER NOT NULL,
    installed_at TIMESTAMP WITH TIME ZONE NOT NULL,
    removed_at TIMESTAMP WITH TIME ZONE,
    installed_by UUID NOT NULL,
    removed_by UUID,
    change_reason TEXT,
    CONSTRAINT uq_drone_battery_installations_1 UNIQUE (drone_id, battery_id, id)
);

CREATE TABLE public.battery_readings (
    id UUID PRIMARY KEY,
    battery_id UUID NOT NULL,
    record_id UUID,
    measured_by UUID,
    measured_at TIMESTAMP WITH TIME ZONE NOT NULL,
    soc_pct NUMERIC,
    soh_pct NUMERIC,
    reading_kind TEXT NOT NULL,
    source_kind TEXT NOT NULL,
    source_reference TEXT,
    import_batch_id UUID,
    charge_state TEXT,
    manual_reason TEXT,
    received_at TIMESTAMP WITH TIME ZONE NOT NULL,
    source_row_number INTEGER,
    CONSTRAINT uq_battery_readings_1 UNIQUE (battery_id, id)
);

CREATE TABLE public.drone_reservations (
    id UUID PRIMARY KEY,
    record_id UUID NOT NULL,
    plan_version INTEGER NOT NULL,
    drone_id UUID NOT NULL,
    reserved_window TSTZRANGE NOT NULL,
    released_at TIMESTAMP WITH TIME ZONE,
    reserved_at TIMESTAMP WITH TIME ZONE NOT NULL,
    release_reason_code TEXT
);

CREATE TABLE public.battery_reservations (
    id UUID PRIMARY KEY,
    record_id UUID NOT NULL,
    plan_version INTEGER NOT NULL,
    battery_id UUID NOT NULL,
    reserved_window TSTZRANGE NOT NULL,
    released_at TIMESTAMP WITH TIME ZONE,
    drone_id UUID NOT NULL,
    battery_installation_id UUID NOT NULL,
    reserved_at TIMESTAMP WITH TIME ZONE NOT NULL,
    release_reason_code TEXT,
    CONSTRAINT uq_battery_reservations_1 UNIQUE (record_id, plan_version, battery_id)
);

CREATE TABLE public.environment_observations (
    id UUID PRIMARY KEY,
    field_id UUID,
    source TEXT NOT NULL,
    data_kind TEXT NOT NULL,
    retrieved_at TIMESTAMP WITH TIME ZONE NOT NULL,
    effective_at TIMESTAMP WITH TIME ZONE NOT NULL,
    measurements JSONB NOT NULL,
    station_id UUID,
    latitude DOUBLE PRECISION NOT NULL,
    longitude DOUBLE PRECISION NOT NULL,
    effective_until TIMESTAMP WITH TIME ZONE,
    wind_speed_mps NUMERIC,
    temperature_c NUMERIC,
    rainfall_mm NUMERIC,
    reported_by UUID,
    issued_at TIMESTAMP WITH TIME ZONE,
    source_observation_key TEXT
);

CREATE TABLE public.drone_maintenance_periods (
    id UUID PRIMARY KEY,
    drone_id UUID NOT NULL,
    opened_by UUID NOT NULL,
    started_at TIMESTAMP WITH TIME ZONE NOT NULL,
    reason TEXT NOT NULL,
    closed_by UUID,
    ended_at TIMESTAMP WITH TIME ZONE,
    outcome TEXT,
    maintenance_status VARCHAR(32) NOT NULL, -- enum maintenance_status
    work_description TEXT NOT NULL,
    maintenance_notes TEXT,
    close_reason TEXT,
    recorded_at TIMESTAMP WITH TIME ZONE NOT NULL,
    closed_at TIMESTAMP WITH TIME ZONE,
    required_battery_count_at_close INTEGER,
    installed_battery_count_at_close INTEGER,
    CONSTRAINT uq_drone_maintenance_periods_1 UNIQUE (drone_id, id)
);

CREATE TABLE public.battery_profile_compatibilities (
    battery_id UUID NOT NULL,
    uav_profile_id UUID NOT NULL,
    verified_by UUID NOT NULL,
    verified_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT pk_battery_profile_compatibilities PRIMARY KEY (battery_id, uav_profile_id)
);

CREATE TABLE public.battery_import_batches (
    id UUID PRIMARY KEY,
    storage_key TEXT NOT NULL,
    imported_by UUID NOT NULL,
    imported_at TIMESTAMP WITH TIME ZONE NOT NULL,
    status TEXT NOT NULL,
    validation_summary JSONB,
    total_row_count INTEGER,
    accepted_row_count INTEGER,
    rejected_row_count INTEGER,
    finished_at TIMESTAMP WITH TIME ZONE
);

CREATE TABLE public.plan_battery_estimates (
    record_id UUID NOT NULL,
    plan_version INTEGER NOT NULL,
    battery_id UUID NOT NULL,
    source_reading_id UUID,
    soc_before_pct NUMERIC,
    soc_after_pct NUMERIC,
    assumptions JSONB NOT NULL,
    source_soh_reading_id UUID,
    predicted_at TIMESTAMP WITH TIME ZONE NOT NULL,
    ready_at TIMESTAMP WITH TIME ZONE,
    projected_at TIMESTAMP WITH TIME ZONE,
    estimated_energy_wh NUMERIC,
    CONSTRAINT pk_plan_battery_estimates PRIMARY KEY (record_id, plan_version, battery_id)
);

CREATE TABLE public.operator_reservations (
    record_id UUID NOT NULL,
    plan_version INTEGER NOT NULL,
    operator_id UUID NOT NULL,
    reserved_window TSTZRANGE NOT NULL,
    reserved_at TIMESTAMP WITH TIME ZONE NOT NULL,
    released_at TIMESTAMP WITH TIME ZONE,
    release_reason_code TEXT,
    CONSTRAINT pk_operator_reservations PRIMARY KEY (record_id, plan_version)
);

CREATE TABLE public.drone_status_events (
    id UUID PRIMARY KEY,
    drone_id UUID NOT NULL,
    previous_status TEXT NOT NULL,
    new_status TEXT NOT NULL,
    reason_code TEXT NOT NULL,
    reason_detail TEXT,
    changed_by UUID,
    changed_at TIMESTAMP WITH TIME ZONE NOT NULL,
    maintenance_id UUID,
    record_id UUID,
    operation_id UUID
);

CREATE TABLE public.drone_maintenance_parts (
    maintenance_id UUID NOT NULL,
    line_no INTEGER NOT NULL,
    part_name TEXT NOT NULL,
    part_number TEXT,
    quantity INTEGER NOT NULL,
    notes TEXT,
    CONSTRAINT pk_drone_maintenance_parts PRIMARY KEY (maintenance_id, line_no)
);

CREATE TABLE public.dss_model_versions (
    id UUID PRIMARY KEY,
    model_code TEXT NOT NULL,
    version_no TEXT NOT NULL,
    parameters JSONB NOT NULL,
    created_by UUID NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    integration_key TEXT NOT NULL,
    description TEXT
);

CREATE TABLE public.flight_assessments (
    id UUID PRIMARY KEY,
    record_id UUID NOT NULL,
    plan_version INTEGER NOT NULL,
    phase VARCHAR(32) NOT NULL, -- enum assessment_phase
    model_version_id UUID,
    state VARCHAR(32) NOT NULL, -- enum assessment_state
    result VARCHAR(32), -- enum flight_assessment_result
    input_snapshot JSONB NOT NULL,
    reason_summary TEXT,
    hard_rule_failed BOOLEAN,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    assessed_at TIMESTAMP WITH TIME ZONE,
    valid_until TIMESTAMP WITH TIME ZONE,
    stale_at TIMESTAMP WITH TIME ZONE,
    stale_reason TEXT,
    operating_config_id UUID NOT NULL,
    policy_version_id UUID NOT NULL,
    model_deployment_id UUID,
    feasibility_score NUMERIC,
    confidence_value NUMERIC,
    confidence_method TEXT,
    decision_basis TEXT,
    explanation JSONB,
    recommended_next_steps JSONB,
    weather_observation_id UUID,
    trigger_kind TEXT NOT NULL,
    stale_reason_code TEXT,
    staled_by UUID,
    drone_status_event_id UUID,
    CONSTRAINT uq_flight_assessments_1 UNIQUE (record_id, id),
    CONSTRAINT uq_flight_assessments_2 UNIQUE (record_id, plan_version, id),
    CONSTRAINT uq_flight_assessments_3 UNIQUE (id, policy_version_id)
);

CREATE TABLE public.dss_overrides (
    id UUID PRIMARY KEY,
    assessment_id UUID NOT NULL,
    original_result VARCHAR(32) NOT NULL, -- enum flight_assessment_result
    replacement_result VARCHAR(32) NOT NULL, -- enum flight_assessment_result
    reason TEXT NOT NULL,
    performed_by UUID NOT NULL,
    performed_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_dss_overrides_1 UNIQUE (assessment_id, id)
);

CREATE TABLE public.flight_approvals (
    id UUID PRIMARY KEY,
    record_id UUID NOT NULL,
    plan_version INTEGER NOT NULL,
    assessment_id UUID NOT NULL,
    override_id UUID,
    operator_id UUID NOT NULL,
    approved_by UUID NOT NULL,
    approved_at TIMESTAMP WITH TIME ZONE NOT NULL,
    revoked_at TIMESTAMP WITH TIME ZONE,
    revocation_reason TEXT,
    revoked_by UUID,
    CONSTRAINT uq_flight_approvals_1 UNIQUE (record_id, plan_version, assessment_id, id, operator_id)
);

CREATE TABLE public.flight_approval_conditions (
    id UUID PRIMARY KEY,
    approval_id UUID NOT NULL,
    statement TEXT NOT NULL,
    owner_id UUID NOT NULL,
    verification_method TEXT NOT NULL,
    CONSTRAINT uq_flight_approval_conditions_1 UNIQUE (approval_id, id)
);

CREATE TABLE public.mission_types (
    id UUID PRIMARY KEY,
    code TEXT NOT NULL UNIQUE,
    name TEXT NOT NULL,
    description TEXT,
    required_field_schema JSONB NOT NULL,
    operating_parameters JSONB NOT NULL,
    is_active BOOLEAN NOT NULL
);

CREATE TABLE public.mission_type_departure_modes (
    mission_type_id UUID NOT NULL,
    departure_mode TEXT NOT NULL,
    default_mode BOOLEAN NOT NULL,
    CONSTRAINT pk_mission_type_departure_modes PRIMARY KEY (mission_type_id, departure_mode)
);

CREATE TABLE public.mission_type_capabilities (
    mission_type_id UUID NOT NULL,
    capability VARCHAR(64) NOT NULL,
    CONSTRAINT pk_mission_type_capabilities PRIMARY KEY (mission_type_id, capability)
);

CREATE TABLE public.operating_config_versions (
    id UUID PRIMARY KEY,
    version_no INTEGER NOT NULL UNIQUE,
    weather_ttl_minutes INTEGER NOT NULL,
    soc_ttl_minutes INTEGER NOT NULL,
    soh_max_age_days INTEGER NOT NULL,
    operating_parameters JSONB NOT NULL,
    created_by UUID NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    activated_at TIMESTAMP WITH TIME ZONE,
    retired_at TIMESTAMP WITH TIME ZONE
);

CREATE TABLE public.safety_policy_versions (
    id UUID PRIMARY KEY,
    policy_code TEXT NOT NULL,
    version_no INTEGER NOT NULL,
    threshold_profile JSONB NOT NULL,
    decision_mapping JSONB NOT NULL,
    reviewed_by UUID,
    published_at TIMESTAMP WITH TIME ZONE,
    retired_at TIMESTAMP WITH TIME ZONE
);

CREATE TABLE public.safety_rule_versions (
    id UUID PRIMARY KEY,
    policy_version_id UUID NOT NULL,
    rule_code TEXT NOT NULL,
    rule_kind TEXT NOT NULL,
    severity TEXT NOT NULL,
    predicate JSONB NOT NULL,
    remediation_hint TEXT,
    enabled BOOLEAN NOT NULL,
    CONSTRAINT uq_safety_rule_versions_1 UNIQUE (policy_version_id, id)
);

CREATE TABLE public.safety_actions (
    id UUID PRIMARY KEY,
    policy_version_id UUID NOT NULL,
    action_code TEXT NOT NULL,
    title TEXT NOT NULL,
    instructions TEXT NOT NULL,
    active BOOLEAN NOT NULL
);

CREATE TABLE public.dss_model_deployments (
    id UUID PRIMARY KEY,
    model_version_id UUID NOT NULL,
    mission_type_id UUID NOT NULL,
    uav_profile_id UUID,
    usage_role TEXT NOT NULL,
    feature_schema JSONB NOT NULL,
    output_mapping JSONB NOT NULL,
    configured_by UUID NOT NULL,
    reviewed_by UUID,
    reviewed_at TIMESTAMP WITH TIME ZONE,
    activated_at TIMESTAMP WITH TIME ZONE,
    retired_at TIMESTAMP WITH TIME ZONE,
    CONSTRAINT uq_dss_model_deployments_1 UNIQUE (id, model_version_id)
);

CREATE TABLE public.assessment_rule_findings (
    assessment_id UUID NOT NULL,
    policy_version_id UUID NOT NULL,
    rule_version_id UUID NOT NULL,
    outcome TEXT NOT NULL,
    observed_evidence JSONB,
    explanation TEXT,
    CONSTRAINT pk_assessment_rule_findings PRIMARY KEY (assessment_id, rule_version_id)
);

CREATE TABLE public.assessment_input_issues (
    id UUID PRIMARY KEY,
    assessment_id UUID NOT NULL,
    input_code TEXT NOT NULL,
    issue_code TEXT NOT NULL,
    details TEXT
);

CREATE TABLE public.assessment_battery_inputs (
    assessment_id UUID NOT NULL,
    record_id UUID NOT NULL,
    plan_version INTEGER NOT NULL,
    battery_id UUID NOT NULL,
    input_source TEXT NOT NULL,
    soc_reading_id UUID,
    soh_reading_id UUID,
    forecast_battery_id UUID,
    applied_soc_pct NUMERIC,
    applied_soh_pct NUMERIC,
    CONSTRAINT pk_assessment_battery_inputs PRIMARY KEY (assessment_id, battery_id)
);

CREATE TABLE public.preflight_checks (
    id UUID PRIMARY KEY,
    record_id UUID NOT NULL,
    plan_version INTEGER NOT NULL,
    assessment_id UUID,
    approval_id UUID,
    operator_id UUID NOT NULL,
    outcome TEXT NOT NULL,
    checked_at TIMESTAMP WITH TIME ZONE NOT NULL,
    checklist_snapshot JSONB NOT NULL,
    hold_reason TEXT,
    weather_observation_id UUID,
    weather_verified_at TIMESTAMP WITH TIME ZONE,
    drone_status_at_check TEXT,
    hold_reason_code TEXT,
    valid_until TIMESTAMP WITH TIME ZONE,
    CONSTRAINT uq_preflight_checks_1 UNIQUE (id, approval_id),
    CONSTRAINT uq_preflight_checks_2 UNIQUE (record_id, plan_version, id)
);

CREATE TABLE public.preflight_condition_checks (
    check_id UUID NOT NULL,
    approval_id UUID NOT NULL,
    condition_id UUID NOT NULL,
    verified_by UUID NOT NULL,
    verified_at TIMESTAMP WITH TIME ZONE NOT NULL,
    met BOOLEAN NOT NULL,
    evidence TEXT,
    CONSTRAINT pk_preflight_condition_checks PRIMARY KEY (check_id, condition_id)
);

CREATE TABLE public.flight_takeoffs (
    record_id UUID PRIMARY KEY,
    plan_version INTEGER NOT NULL,
    preflight_check_id UUID NOT NULL UNIQUE,
    request_id UUID NOT NULL UNIQUE,
    confirmed_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE public.flight_events (
    id UUID PRIMARY KEY,
    record_id UUID NOT NULL,
    reported_by UUID NOT NULL,
    occurred_at TIMESTAMP WITH TIME ZONE NOT NULL,
    event_type TEXT NOT NULL,
    severity TEXT,
    details TEXT NOT NULL,
    evidence JSONB,
    reported_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE public.flight_results (
    record_id UUID PRIMARY KEY,
    recorded_by UUID NOT NULL,
    landed_at TIMESTAMP WITH TIME ZONE NOT NULL,
    recorded_at TIMESTAMP WITH TIME ZONE NOT NULL,
    worked_area_m2 NUMERIC NOT NULL,
    worked_area_geojson JSONB,
    abort_reason TEXT,
    evidence JSONB,
    operational_outcome TEXT NOT NULL,
    safe_stop_confirmed_at TIMESTAMP WITH TIME ZONE NOT NULL,
    result_request_id UUID NOT NULL UNIQUE
);

CREATE TABLE public.postflight_reviews (
    record_id UUID PRIMARY KEY
);

CREATE TABLE public.flight_event_actions (
    id UUID PRIMARY KEY,
    event_id UUID NOT NULL,
    safety_action_id UUID,
    recorded_by UUID NOT NULL,
    action_text TEXT NOT NULL,
    resolution TEXT,
    acted_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE public.postflight_review_revisions (
    record_id UUID NOT NULL,
    revision_no INTEGER NOT NULL,
    label VARCHAR(32), -- enum postflight_label
    evidence TEXT,
    insufficient_evidence_reason TEXT,
    change_reason TEXT,
    reviewed_by UUID NOT NULL,
    reviewed_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT pk_postflight_review_revisions PRIMARY KEY (record_id, revision_no)
);

CREATE TABLE public.preflight_battery_checks (
    preflight_check_id UUID NOT NULL,
    record_id UUID NOT NULL,
    plan_version INTEGER NOT NULL,
    battery_id UUID NOT NULL,
    soc_reading_id UUID,
    soh_reading_id UUID,
    observed_charge_state TEXT,
    result_code TEXT NOT NULL,
    reason TEXT,
    CONSTRAINT pk_preflight_battery_checks PRIMARY KEY (preflight_check_id, battery_id)
);

-- Khoá ngoại

ALTER TABLE public.customer_profiles ADD CONSTRAINT fk_customer_profiles_user_id
    FOREIGN KEY (user_id) REFERENCES public.user_accounts (id);
ALTER TABLE public.farm_assignments ADD CONSTRAINT fk_farm_assignments_farm_id
    FOREIGN KEY (farm_id) REFERENCES public.farms (id);
ALTER TABLE public.farm_assignments ADD CONSTRAINT fk_farm_assignments_customer_id
    FOREIGN KEY (customer_id) REFERENCES public.customer_profiles (user_id);
ALTER TABLE public.farm_assignments ADD CONSTRAINT fk_farm_assignments_assigned_by
    FOREIGN KEY (assigned_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.audit_events ADD CONSTRAINT fk_audit_events_actor_id
    FOREIGN KEY (actor_id) REFERENCES public.user_accounts (id);
ALTER TABLE public.audit_events ADD CONSTRAINT fk_audit_events_ticket_id
    FOREIGN KEY (ticket_id) REFERENCES public.tickets (id);
ALTER TABLE public.tickets ADD CONSTRAINT fk_tickets_created_by
    FOREIGN KEY (created_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.tickets ADD CONSTRAINT fk_tickets_assigned_manager_id
    FOREIGN KEY (assigned_manager_id) REFERENCES public.user_accounts (id);
ALTER TABLE public.tickets ADD CONSTRAINT fk_tickets_resolved_by
    FOREIGN KEY (resolved_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.tickets ADD CONSTRAINT fk_tickets_accepted_by
    FOREIGN KEY (accepted_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.tickets ADD CONSTRAINT fk_tickets_closed_by
    FOREIGN KEY (closed_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.tickets ADD CONSTRAINT fk_tickets_customer_id
    FOREIGN KEY (customer_id) REFERENCES public.customer_profiles (user_id);
ALTER TABLE public.tickets ADD CONSTRAINT fk_tickets_mission_type_id
    FOREIGN KEY (mission_type_id) REFERENCES public.mission_types (id);
ALTER TABLE public.ticket_requirement_revisions ADD CONSTRAINT fk_ticket_requirement_revisions_proposed_by
    FOREIGN KEY (proposed_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.ticket_requirement_revisions ADD CONSTRAINT fk_ticket_requirement_revisions_applied_by
    FOREIGN KEY (applied_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.ticket_requirement_revisions ADD CONSTRAINT fk_ticket_requirement_revisions_confirmation_requested_by
    FOREIGN KEY (confirmation_requested_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.ticket_requirement_revisions ADD CONSTRAINT fk_ticket_requirement_revisions_field_id
    FOREIGN KEY (field_id) REFERENCES public.fields (id);
ALTER TABLE public.ticket_requirement_revisions ADD CONSTRAINT fk_ticket_requirement_revisions_confirmed_by
    FOREIGN KEY (confirmed_by) REFERENCES public.customer_profiles (user_id);
ALTER TABLE public.ticket_requirement_revisions ADD CONSTRAINT fk_ticket_requirement_revisions_ticket_id
    FOREIGN KEY (ticket_id) REFERENCES public.tickets (id);
ALTER TABLE public.ticket_requirement_revisions ADD CONSTRAINT fk_ticket_requirement_revisions_mission_type_id
    FOREIGN KEY (mission_type_id) REFERENCES public.mission_types (id);
ALTER TABLE public.flight_records ADD CONSTRAINT fk_flight_records_ticket_id
    FOREIGN KEY (ticket_id) REFERENCES public.tickets (id);
ALTER TABLE public.flight_records ADD CONSTRAINT fk_flight_records_ticket_id_previous_record_id
    FOREIGN KEY (ticket_id, previous_record_id) REFERENCES public.flight_records (ticket_id, id);
ALTER TABLE public.flight_plan_versions ADD CONSTRAINT fk_flight_plan_versions_drone_id
    FOREIGN KEY (drone_id) REFERENCES public.drones (id);
ALTER TABLE public.flight_plan_versions ADD CONSTRAINT fk_flight_plan_versions_planned_by
    FOREIGN KEY (planned_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.flight_plan_versions ADD CONSTRAINT fk_flight_plan_versions_operator_id
    FOREIGN KEY (operator_id) REFERENCES public.user_accounts (id);
ALTER TABLE public.flight_plan_versions ADD CONSTRAINT fk_flight_plan_versions_station_id
    FOREIGN KEY (station_id) REFERENCES public.flight_stations (id);
ALTER TABLE public.flight_plan_versions ADD CONSTRAINT fk_flight_plan_versions_ticket_id_record_id
    FOREIGN KEY (ticket_id, record_id) REFERENCES public.flight_records (ticket_id, id);
ALTER TABLE public.flight_plan_versions ADD CONSTRAINT fk_flight_plan_versions_ticket_id_requirement_revision_no
    FOREIGN KEY (ticket_id, requirement_revision_no) REFERENCES public.ticket_requirement_revisions (ticket_id, revision_no);
ALTER TABLE public.flight_plan_versions ADD CONSTRAINT fk_flight_plan_versions_ticket_id_planning_run_id
    FOREIGN KEY (ticket_id, planning_run_id) REFERENCES public.planning_runs (ticket_id, id);
ALTER TABLE public.flight_plan_versions ADD CONSTRAINT fk_flight_plan_versions_planning_run_id_time_option_id
    FOREIGN KEY (planning_run_id, time_option_id) REFERENCES public.planning_time_options (planning_run_id, id);
ALTER TABLE public.flight_plan_versions ADD CONSTRAINT fk_flight_plan_versions_time_option_id_drone_id_drone_option_id
    FOREIGN KEY (time_option_id, drone_id, drone_option_id) REFERENCES public.planning_drone_options (time_option_id, drone_id, id);
ALTER TABLE public.flight_plan_versions ADD CONSTRAINT fk_flight_plan_versions_time_opt_operator_operator
    FOREIGN KEY (time_option_id, operator_id, operator_option_id) REFERENCES public.planning_operator_options (time_option_id, operator_id, id);
ALTER TABLE public.ticket_events ADD CONSTRAINT fk_ticket_events_actor_id
    FOREIGN KEY (actor_id) REFERENCES public.user_accounts (id);
ALTER TABLE public.ticket_events ADD CONSTRAINT fk_ticket_events_ticket_id
    FOREIGN KEY (ticket_id) REFERENCES public.tickets (id);
ALTER TABLE public.ticket_events ADD CONSTRAINT fk_ticket_events_ticket_id_record_id
    FOREIGN KEY (ticket_id, record_id) REFERENCES public.flight_records (ticket_id, id);
ALTER TABLE public.ticket_events ADD CONSTRAINT fk_ticket_events_record_id_assessment_id
    FOREIGN KEY (record_id, assessment_id) REFERENCES public.flight_assessments (record_id, id);
ALTER TABLE public.field_requests ADD CONSTRAINT fk_field_requests_farm_id
    FOREIGN KEY (farm_id) REFERENCES public.farms (id);
ALTER TABLE public.field_requests ADD CONSTRAINT fk_field_requests_created_field_id
    FOREIGN KEY (created_field_id) REFERENCES public.fields (id);
ALTER TABLE public.field_requests ADD CONSTRAINT fk_field_requests_verified_by
    FOREIGN KEY (verified_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.field_requests ADD CONSTRAINT fk_field_requests_ticket_id
    FOREIGN KEY (ticket_id) REFERENCES public.tickets (id);
ALTER TABLE public.ticket_messages ADD CONSTRAINT fk_ticket_messages_author_id
    FOREIGN KEY (author_id) REFERENCES public.user_accounts (id);
ALTER TABLE public.ticket_messages ADD CONSTRAINT fk_ticket_messages_ticket_id
    FOREIGN KEY (ticket_id) REFERENCES public.tickets (id);
ALTER TABLE public.ticket_attachments ADD CONSTRAINT fk_ticket_attachments_message_id
    FOREIGN KEY (message_id) REFERENCES public.ticket_messages (id);
ALTER TABLE public.ticket_cancellation_requests ADD CONSTRAINT fk_ticket_cancellation_requests_requested_by
    FOREIGN KEY (requested_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.ticket_cancellation_requests ADD CONSTRAINT fk_ticket_cancellation_requests_decided_by
    FOREIGN KEY (decided_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.ticket_cancellation_requests ADD CONSTRAINT fk_ticket_cancellation_requests_ticket_id
    FOREIGN KEY (ticket_id) REFERENCES public.tickets (id);
ALTER TABLE public.customer_notifications ADD CONSTRAINT fk_customer_notifications_recipient_id
    FOREIGN KEY (recipient_id) REFERENCES public.customer_profiles (user_id);
ALTER TABLE public.customer_notifications ADD CONSTRAINT fk_customer_notifications_ticket_id
    FOREIGN KEY (ticket_id) REFERENCES public.tickets (id);
ALTER TABLE public.ticket_record_publications ADD CONSTRAINT fk_ticket_record_publications_published_by
    FOREIGN KEY (published_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.ticket_record_publications ADD CONSTRAINT fk_ticket_record_publications_record_id_plan_version
    FOREIGN KEY (record_id, plan_version) REFERENCES public.flight_plan_versions (record_id, plan_version);
ALTER TABLE public.planning_runs ADD CONSTRAINT fk_planning_runs_requested_by
    FOREIGN KEY (requested_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.planning_runs ADD CONSTRAINT fk_planning_runs_accepted_by
    FOREIGN KEY (accepted_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.planning_runs ADD CONSTRAINT fk_planning_runs_ticket_id
    FOREIGN KEY (ticket_id) REFERENCES public.tickets (id);
ALTER TABLE public.planning_runs ADD CONSTRAINT fk_planning_runs_operating_config_id
    FOREIGN KEY (operating_config_id) REFERENCES public.operating_config_versions (id);
ALTER TABLE public.planning_runs ADD CONSTRAINT fk_planning_runs_station_id
    FOREIGN KEY (station_id) REFERENCES public.flight_stations (id);
ALTER TABLE public.planning_runs ADD CONSTRAINT fk_planning_runs_ticket_id_existing_record_id
    FOREIGN KEY (ticket_id, existing_record_id) REFERENCES public.flight_records (ticket_id, id);
ALTER TABLE public.planning_runs ADD CONSTRAINT fk_planning_runs_ticket_id_requirement_revision_no
    FOREIGN KEY (ticket_id, requirement_revision_no) REFERENCES public.ticket_requirement_revisions (ticket_id, revision_no);
ALTER TABLE public.planning_runs ADD CONSTRAINT fk_planning_runs_id_selected_time_option_id
    FOREIGN KEY (id, selected_time_option_id) REFERENCES public.planning_time_options (planning_run_id, id);
ALTER TABLE public.planning_runs ADD CONSTRAINT fk_planning_runs_accepted_drone_option
    FOREIGN KEY (selected_time_option_id, accepted_drone_option_id) REFERENCES public.planning_drone_options (time_option_id, id);
ALTER TABLE public.planning_runs ADD CONSTRAINT fk_planning_runs_accepted_operator_option
    FOREIGN KEY (selected_time_option_id, accepted_operator_option_id) REFERENCES public.planning_operator_options (time_option_id, id);
ALTER TABLE public.planning_time_options ADD CONSTRAINT fk_planning_time_options_planning_run_id
    FOREIGN KEY (planning_run_id) REFERENCES public.planning_runs (id);
ALTER TABLE public.planning_time_options ADD CONSTRAINT fk_planning_time_options_weather_observation_id
    FOREIGN KEY (weather_observation_id) REFERENCES public.environment_observations (id);
ALTER TABLE public.planning_drone_options ADD CONSTRAINT fk_planning_drone_options_drone_id
    FOREIGN KEY (drone_id) REFERENCES public.drones (id);
ALTER TABLE public.planning_drone_options ADD CONSTRAINT fk_planning_drone_options_time_option_id
    FOREIGN KEY (time_option_id) REFERENCES public.planning_time_options (id);
ALTER TABLE public.flight_plan_segments ADD CONSTRAINT fk_flight_plan_segments_record_id_plan_version
    FOREIGN KEY (record_id, plan_version) REFERENCES public.flight_plan_versions (record_id, plan_version);
ALTER TABLE public.planning_operator_options ADD CONSTRAINT fk_planning_operator_options_operator_id
    FOREIGN KEY (operator_id) REFERENCES public.user_accounts (id);
ALTER TABLE public.planning_operator_options ADD CONSTRAINT fk_planning_operator_options_time_option_id
    FOREIGN KEY (time_option_id) REFERENCES public.planning_time_options (id);
ALTER TABLE public.drone_battery_installations ADD CONSTRAINT fk_drone_battery_installations_drone_id
    FOREIGN KEY (drone_id) REFERENCES public.drones (id);
ALTER TABLE public.drone_battery_installations ADD CONSTRAINT fk_drone_battery_installations_installed_by
    FOREIGN KEY (installed_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.drone_battery_installations ADD CONSTRAINT fk_drone_battery_installations_removed_by
    FOREIGN KEY (removed_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.drone_battery_installations ADD CONSTRAINT fk_drone_battery_installations_battery_id
    FOREIGN KEY (battery_id) REFERENCES public.batteries (id);
ALTER TABLE public.battery_readings ADD CONSTRAINT fk_battery_readings_measured_by
    FOREIGN KEY (measured_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.battery_readings ADD CONSTRAINT fk_battery_readings_record_id
    FOREIGN KEY (record_id) REFERENCES public.flight_records (id);
ALTER TABLE public.battery_readings ADD CONSTRAINT fk_battery_readings_battery_id
    FOREIGN KEY (battery_id) REFERENCES public.batteries (id);
ALTER TABLE public.battery_readings ADD CONSTRAINT fk_battery_readings_import_batch_id
    FOREIGN KEY (import_batch_id) REFERENCES public.battery_import_batches (id);
ALTER TABLE public.drone_reservations ADD CONSTRAINT fk_drone_reservations_drone_id
    FOREIGN KEY (drone_id) REFERENCES public.drones (id);
ALTER TABLE public.drone_reservations ADD CONSTRAINT fk_drone_reservations_record_id_plan_version_drone_id
    FOREIGN KEY (record_id, plan_version, drone_id) REFERENCES public.flight_plan_versions (record_id, plan_version, drone_id);
ALTER TABLE public.battery_reservations ADD CONSTRAINT fk_battery_reservations_record_id_plan_version_drone_id
    FOREIGN KEY (record_id, plan_version, drone_id) REFERENCES public.flight_plan_versions (record_id, plan_version, drone_id);
ALTER TABLE public.battery_reservations ADD CONSTRAINT fk_battery_reservations_battery_id
    FOREIGN KEY (battery_id) REFERENCES public.batteries (id);
ALTER TABLE public.battery_reservations ADD CONSTRAINT fk_battery_reservations_drone_id_battery__battery_
    FOREIGN KEY (drone_id, battery_id, battery_installation_id) REFERENCES public.drone_battery_installations (drone_id, battery_id, id);
ALTER TABLE public.environment_observations ADD CONSTRAINT fk_environment_observations_field_id
    FOREIGN KEY (field_id) REFERENCES public.fields (id);
ALTER TABLE public.environment_observations ADD CONSTRAINT fk_environment_observations_reported_by
    FOREIGN KEY (reported_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.environment_observations ADD CONSTRAINT fk_environment_observations_station_id
    FOREIGN KEY (station_id) REFERENCES public.flight_stations (id);
ALTER TABLE public.drone_maintenance_periods ADD CONSTRAINT fk_drone_maintenance_periods_drone_id
    FOREIGN KEY (drone_id) REFERENCES public.drones (id);
ALTER TABLE public.drone_maintenance_periods ADD CONSTRAINT fk_drone_maintenance_periods_opened_by
    FOREIGN KEY (opened_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.drone_maintenance_periods ADD CONSTRAINT fk_drone_maintenance_periods_closed_by
    FOREIGN KEY (closed_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.battery_profile_compatibilities ADD CONSTRAINT fk_battery_profile_compatibilities_uav_profile_id
    FOREIGN KEY (uav_profile_id) REFERENCES public.uav_profiles (id);
ALTER TABLE public.battery_profile_compatibilities ADD CONSTRAINT fk_battery_profile_compatibilities_verified_by
    FOREIGN KEY (verified_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.battery_profile_compatibilities ADD CONSTRAINT fk_battery_profile_compatibilities_battery_id
    FOREIGN KEY (battery_id) REFERENCES public.batteries (id);
ALTER TABLE public.battery_import_batches ADD CONSTRAINT fk_battery_import_batches_imported_by
    FOREIGN KEY (imported_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.plan_battery_estimates ADD CONSTRAINT fk_plan_battery_estimates_battery_id
    FOREIGN KEY (battery_id) REFERENCES public.batteries (id);
ALTER TABLE public.plan_battery_estimates ADD CONSTRAINT fk_plan_battery_estimates_record_id_plan_version_battery_id
    FOREIGN KEY (record_id, plan_version, battery_id) REFERENCES public.battery_reservations (record_id, plan_version, battery_id);
ALTER TABLE public.plan_battery_estimates ADD CONSTRAINT fk_plan_battery_estimates_battery_id_source_reading_id
    FOREIGN KEY (battery_id, source_reading_id) REFERENCES public.battery_readings (battery_id, id);
ALTER TABLE public.plan_battery_estimates ADD CONSTRAINT fk_plan_battery_estimates_battery_id_source_soh_reading_id
    FOREIGN KEY (battery_id, source_soh_reading_id) REFERENCES public.battery_readings (battery_id, id);
ALTER TABLE public.operator_reservations ADD CONSTRAINT fk_operator_reservations_operator_id
    FOREIGN KEY (operator_id) REFERENCES public.user_accounts (id);
ALTER TABLE public.operator_reservations ADD CONSTRAINT fk_operator_reservations_record_id_plan_version_operator_id
    FOREIGN KEY (record_id, plan_version, operator_id) REFERENCES public.flight_plan_versions (record_id, plan_version, operator_id);
ALTER TABLE public.drone_status_events ADD CONSTRAINT fk_drone_status_events_drone_id
    FOREIGN KEY (drone_id) REFERENCES public.drones (id);
ALTER TABLE public.drone_status_events ADD CONSTRAINT fk_drone_status_events_changed_by
    FOREIGN KEY (changed_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.drone_status_events ADD CONSTRAINT fk_drone_status_events_record_id
    FOREIGN KEY (record_id) REFERENCES public.flight_records (id);
ALTER TABLE public.drone_status_events ADD CONSTRAINT fk_drone_status_events_drone_id_maintenance_id
    FOREIGN KEY (drone_id, maintenance_id) REFERENCES public.drone_maintenance_periods (drone_id, id);
ALTER TABLE public.drone_maintenance_parts ADD CONSTRAINT fk_drone_maintenance_parts_maintenance_id
    FOREIGN KEY (maintenance_id) REFERENCES public.drone_maintenance_periods (id);
ALTER TABLE public.dss_model_versions ADD CONSTRAINT fk_dss_model_versions_created_by
    FOREIGN KEY (created_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.flight_assessments ADD CONSTRAINT fk_flight_assessments_staled_by
    FOREIGN KEY (staled_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.flight_assessments ADD CONSTRAINT fk_flight_assessments_record_id_plan_version
    FOREIGN KEY (record_id, plan_version) REFERENCES public.flight_plan_versions (record_id, plan_version);
ALTER TABLE public.flight_assessments ADD CONSTRAINT fk_flight_assessments_weather_observation_id
    FOREIGN KEY (weather_observation_id) REFERENCES public.environment_observations (id);
ALTER TABLE public.flight_assessments ADD CONSTRAINT fk_flight_assessments_drone_status_event_id
    FOREIGN KEY (drone_status_event_id) REFERENCES public.drone_status_events (id);
ALTER TABLE public.flight_assessments ADD CONSTRAINT fk_flight_assessments_model_version_id
    FOREIGN KEY (model_version_id) REFERENCES public.dss_model_versions (id);
ALTER TABLE public.flight_assessments ADD CONSTRAINT fk_flight_assessments_operating_config_id
    FOREIGN KEY (operating_config_id) REFERENCES public.operating_config_versions (id);
ALTER TABLE public.flight_assessments ADD CONSTRAINT fk_flight_assessments_policy_version_id
    FOREIGN KEY (policy_version_id) REFERENCES public.safety_policy_versions (id);
ALTER TABLE public.flight_assessments ADD CONSTRAINT fk_flight_assessments_model_deployment_id_model_version_id
    FOREIGN KEY (model_deployment_id, model_version_id) REFERENCES public.dss_model_deployments (id, model_version_id);
ALTER TABLE public.dss_overrides ADD CONSTRAINT fk_dss_overrides_performed_by
    FOREIGN KEY (performed_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.dss_overrides ADD CONSTRAINT fk_dss_overrides_assessment_id
    FOREIGN KEY (assessment_id) REFERENCES public.flight_assessments (id);
ALTER TABLE public.flight_approvals ADD CONSTRAINT fk_flight_approvals_operator_id
    FOREIGN KEY (operator_id) REFERENCES public.user_accounts (id);
ALTER TABLE public.flight_approvals ADD CONSTRAINT fk_flight_approvals_approved_by
    FOREIGN KEY (approved_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.flight_approvals ADD CONSTRAINT fk_flight_approvals_revoked_by
    FOREIGN KEY (revoked_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.flight_approvals ADD CONSTRAINT fk_flight_approvals_record_id_plan_version_operator_id
    FOREIGN KEY (record_id, plan_version, operator_id) REFERENCES public.flight_plan_versions (record_id, plan_version, operator_id);
ALTER TABLE public.flight_approvals ADD CONSTRAINT fk_flight_approvals_record_id_plan_version_assessment_id
    FOREIGN KEY (record_id, plan_version, assessment_id) REFERENCES public.flight_assessments (record_id, plan_version, id);
ALTER TABLE public.flight_approvals ADD CONSTRAINT fk_flight_approvals_assessment_id_override_id
    FOREIGN KEY (assessment_id, override_id) REFERENCES public.dss_overrides (assessment_id, id);
ALTER TABLE public.flight_approval_conditions ADD CONSTRAINT fk_flight_approval_conditions_owner_id
    FOREIGN KEY (owner_id) REFERENCES public.user_accounts (id);
ALTER TABLE public.flight_approval_conditions ADD CONSTRAINT fk_flight_approval_conditions_approval_id
    FOREIGN KEY (approval_id) REFERENCES public.flight_approvals (id);
ALTER TABLE public.mission_type_departure_modes ADD CONSTRAINT fk_mission_type_departure_modes_mission_type_id
    FOREIGN KEY (mission_type_id) REFERENCES public.mission_types (id);
ALTER TABLE public.mission_type_capabilities ADD CONSTRAINT fk_mission_type_capabilities_mission_type_id
    FOREIGN KEY (mission_type_id) REFERENCES public.mission_types (id);
ALTER TABLE public.operating_config_versions ADD CONSTRAINT fk_operating_config_versions_created_by
    FOREIGN KEY (created_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.safety_policy_versions ADD CONSTRAINT fk_safety_policy_versions_reviewed_by
    FOREIGN KEY (reviewed_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.safety_rule_versions ADD CONSTRAINT fk_safety_rule_versions_policy_version_id
    FOREIGN KEY (policy_version_id) REFERENCES public.safety_policy_versions (id);
ALTER TABLE public.safety_actions ADD CONSTRAINT fk_safety_actions_policy_version_id
    FOREIGN KEY (policy_version_id) REFERENCES public.safety_policy_versions (id);
ALTER TABLE public.dss_model_deployments ADD CONSTRAINT fk_dss_model_deployments_uav_profile_id
    FOREIGN KEY (uav_profile_id) REFERENCES public.uav_profiles (id);
ALTER TABLE public.dss_model_deployments ADD CONSTRAINT fk_dss_model_deployments_configured_by
    FOREIGN KEY (configured_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.dss_model_deployments ADD CONSTRAINT fk_dss_model_deployments_reviewed_by
    FOREIGN KEY (reviewed_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.dss_model_deployments ADD CONSTRAINT fk_dss_model_deployments_model_version_id
    FOREIGN KEY (model_version_id) REFERENCES public.dss_model_versions (id);
ALTER TABLE public.dss_model_deployments ADD CONSTRAINT fk_dss_model_deployments_mission_type_id
    FOREIGN KEY (mission_type_id) REFERENCES public.mission_types (id);
ALTER TABLE public.assessment_rule_findings ADD CONSTRAINT fk_assessment_rule_findings_assessment_id_policy_version_id
    FOREIGN KEY (assessment_id, policy_version_id) REFERENCES public.flight_assessments (id, policy_version_id);
ALTER TABLE public.assessment_rule_findings ADD CONSTRAINT fk_assessment_rule_findings_policy_version_id_rule_version_id
    FOREIGN KEY (policy_version_id, rule_version_id) REFERENCES public.safety_rule_versions (policy_version_id, id);
ALTER TABLE public.assessment_input_issues ADD CONSTRAINT fk_assessment_input_issues_assessment_id
    FOREIGN KEY (assessment_id) REFERENCES public.flight_assessments (id);
ALTER TABLE public.assessment_battery_inputs ADD CONSTRAINT fk_assessment_battery_inputs_record_i_plan_ver_forecast
    FOREIGN KEY (record_id, plan_version, forecast_battery_id) REFERENCES public.plan_battery_estimates (record_id, plan_version, battery_id);
ALTER TABLE public.assessment_battery_inputs ADD CONSTRAINT fk_assessment_battery_inputs_record_id_plan_version_battery_id
    FOREIGN KEY (record_id, plan_version, battery_id) REFERENCES public.battery_reservations (record_id, plan_version, battery_id);
ALTER TABLE public.assessment_battery_inputs ADD CONSTRAINT fk_assessment_battery_inputs_battery_id_soc_reading_id
    FOREIGN KEY (battery_id, soc_reading_id) REFERENCES public.battery_readings (battery_id, id);
ALTER TABLE public.assessment_battery_inputs ADD CONSTRAINT fk_assessment_battery_inputs_battery_id_soh_reading_id
    FOREIGN KEY (battery_id, soh_reading_id) REFERENCES public.battery_readings (battery_id, id);
ALTER TABLE public.assessment_battery_inputs ADD CONSTRAINT fk_assessment_battery_inputs_record_i_plan_ver_assessme
    FOREIGN KEY (record_id, plan_version, assessment_id) REFERENCES public.flight_assessments (record_id, plan_version, id);
ALTER TABLE public.preflight_checks ADD CONSTRAINT fk_preflight_checks_operator_id
    FOREIGN KEY (operator_id) REFERENCES public.user_accounts (id);
ALTER TABLE public.preflight_checks ADD CONSTRAINT fk_preflight_checks_record_id_plan_version_operator_id
    FOREIGN KEY (record_id, plan_version, operator_id) REFERENCES public.flight_plan_versions (record_id, plan_version, operator_id);
ALTER TABLE public.preflight_checks ADD CONSTRAINT fk_preflight_checks_weather_observation_id
    FOREIGN KEY (weather_observation_id) REFERENCES public.environment_observations (id);
ALTER TABLE public.preflight_checks ADD CONSTRAINT fk_preflight_checks_record_id_plan_version_assessment_id
    FOREIGN KEY (record_id, plan_version, assessment_id) REFERENCES public.flight_assessments (record_id, plan_version, id);
ALTER TABLE public.preflight_checks ADD CONSTRAINT fk_preflight_checks_record_i_plan_ver_assessme_approval_operato
    FOREIGN KEY (record_id, plan_version, assessment_id, approval_id, operator_id) REFERENCES public.flight_approvals (record_id, plan_version, assessment_id, id, operator_id);
ALTER TABLE public.preflight_condition_checks ADD CONSTRAINT fk_preflight_condition_checks_verified_by
    FOREIGN KEY (verified_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.preflight_condition_checks ADD CONSTRAINT fk_preflight_condition_checks_approval_id_condition_id
    FOREIGN KEY (approval_id, condition_id) REFERENCES public.flight_approval_conditions (approval_id, id);
ALTER TABLE public.preflight_condition_checks ADD CONSTRAINT fk_preflight_condition_checks_check_id_approval_id
    FOREIGN KEY (check_id, approval_id) REFERENCES public.preflight_checks (id, approval_id);
ALTER TABLE public.flight_takeoffs ADD CONSTRAINT fk_flight_takeoffs_record_id_plan_version_preflight_check_id
    FOREIGN KEY (record_id, plan_version, preflight_check_id) REFERENCES public.preflight_checks (record_id, plan_version, id);
ALTER TABLE public.flight_events ADD CONSTRAINT fk_flight_events_reported_by
    FOREIGN KEY (reported_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.flight_events ADD CONSTRAINT fk_flight_events_record_id
    FOREIGN KEY (record_id) REFERENCES public.flight_takeoffs (record_id);
ALTER TABLE public.flight_results ADD CONSTRAINT fk_flight_results_recorded_by
    FOREIGN KEY (recorded_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.flight_results ADD CONSTRAINT fk_flight_results_record_id
    FOREIGN KEY (record_id) REFERENCES public.flight_takeoffs (record_id);
ALTER TABLE public.postflight_reviews ADD CONSTRAINT fk_postflight_reviews_record_id
    FOREIGN KEY (record_id) REFERENCES public.flight_results (record_id);
ALTER TABLE public.flight_event_actions ADD CONSTRAINT fk_flight_event_actions_recorded_by
    FOREIGN KEY (recorded_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.flight_event_actions ADD CONSTRAINT fk_flight_event_actions_safety_action_id
    FOREIGN KEY (safety_action_id) REFERENCES public.safety_actions (id);
ALTER TABLE public.flight_event_actions ADD CONSTRAINT fk_flight_event_actions_event_id
    FOREIGN KEY (event_id) REFERENCES public.flight_events (id);
ALTER TABLE public.postflight_review_revisions ADD CONSTRAINT fk_postflight_review_revisions_reviewed_by
    FOREIGN KEY (reviewed_by) REFERENCES public.user_accounts (id);
ALTER TABLE public.postflight_review_revisions ADD CONSTRAINT fk_postflight_review_revisions_record_id
    FOREIGN KEY (record_id) REFERENCES public.postflight_reviews (record_id);
ALTER TABLE public.preflight_battery_checks ADD CONSTRAINT fk_preflight_battery_checks_record_id_plan_version_battery_id
    FOREIGN KEY (record_id, plan_version, battery_id) REFERENCES public.battery_reservations (record_id, plan_version, battery_id);
ALTER TABLE public.preflight_battery_checks ADD CONSTRAINT fk_preflight_battery_checks_battery_id_soc_reading_id
    FOREIGN KEY (battery_id, soc_reading_id) REFERENCES public.battery_readings (battery_id, id);
ALTER TABLE public.preflight_battery_checks ADD CONSTRAINT fk_preflight_battery_checks_battery_id_soh_reading_id
    FOREIGN KEY (battery_id, soh_reading_id) REFERENCES public.battery_readings (battery_id, id);
ALTER TABLE public.preflight_battery_checks ADD CONSTRAINT fk_preflight_battery_checks_record_i_plan_ver_prefligh
    FOREIGN KEY (record_id, plan_version, preflight_check_id) REFERENCES public.preflight_checks (record_id, plan_version, id);
