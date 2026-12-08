-- ERD V3: các bảng mới chỉ cho role backend truy cập, giống chính sách của bảng auth, khu vực và fleet.
DO $$
DECLARE
    t TEXT;
    tables TEXT[] := ARRAY[
        'customer_profiles', 'farm_assignments', 'audit_events', 'tickets',
        'ticket_requirement_revisions', 'flight_records', 'flight_stations', 'flight_plan_versions',
        'ticket_events', 'field_requests', 'ticket_messages', 'ticket_attachments',
        'ticket_cancellation_requests', 'customer_notifications', 'ticket_record_publications', 'planning_runs',
        'planning_time_options', 'planning_drone_options', 'flight_plan_segments', 'planning_operator_options',
        'batteries', 'drone_battery_installations', 'battery_readings', 'drone_reservations',
        'battery_reservations', 'environment_observations', 'drone_maintenance_periods', 'battery_profile_compatibilities',
        'battery_import_batches', 'plan_battery_estimates', 'operator_reservations', 'drone_status_events',
        'drone_maintenance_parts', 'dss_model_versions', 'flight_assessments', 'dss_overrides',
        'flight_approvals', 'flight_approval_conditions', 'mission_types', 'mission_type_departure_modes',
        'mission_type_capabilities', 'operating_config_versions', 'safety_policy_versions', 'safety_rule_versions',
        'safety_actions', 'dss_model_deployments', 'assessment_rule_findings', 'assessment_input_issues',
        'assessment_battery_inputs', 'preflight_checks', 'preflight_condition_checks', 'flight_takeoffs',
        'flight_events', 'flight_results', 'postflight_reviews', 'flight_event_actions',
        'postflight_review_revisions', 'preflight_battery_checks'
    ];
BEGIN
    FOREACH t IN ARRAY tables LOOP
        EXECUTE format('REVOKE ALL ON TABLE public.%I FROM PUBLIC', t);
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'anon') THEN
            EXECUTE format('REVOKE ALL ON TABLE public.%I FROM anon', t);
        END IF;
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'authenticated') THEN
            EXECUTE format('REVOKE ALL ON TABLE public.%I FROM authenticated', t);
        END IF;
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'service_role') THEN
            EXECUTE format('REVOKE ALL ON TABLE public.%I FROM service_role', t);
        END IF;
        EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.%I TO fivebros_backend', t);
        EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format(
            'CREATE POLICY backend_access ON public.%I FOR ALL TO fivebros_backend USING (true) WITH CHECK (true)', t);
        EXECUTE format('ALTER TABLE public.%I FORCE ROW LEVEL SECURITY', t);
    END LOOP;
END $$;
