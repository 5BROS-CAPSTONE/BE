ALTER TABLE public.tickets
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN updated_at TIMESTAMPTZ,
    ADD COLUMN updated_by UUID REFERENCES public.user_accounts (id);

UPDATE public.tickets
SET updated_at = GREATEST(created_at, submitted_at, accepted_at, resolved_at, closed_at);

ALTER TABLE public.tickets ALTER COLUMN updated_at SET NOT NULL;

ALTER TABLE public.ticket_requirement_revisions
    ADD CONSTRAINT ck_ticket_requirement_revision_status
        CHECK (revision_status IN ('DRAFT', 'WAITING_CUSTOMER', 'APPLIED', 'REJECTED', 'SUPERSEDED'));

CREATE UNIQUE INDEX uq_ticket_requirement_applied
    ON public.ticket_requirement_revisions (ticket_id) WHERE revision_status = 'APPLIED';
CREATE UNIQUE INDEX uq_ticket_requirement_draft
    ON public.ticket_requirement_revisions (ticket_id) WHERE revision_status = 'DRAFT';
CREATE UNIQUE INDEX uq_ticket_requirement_waiting_customer
    ON public.ticket_requirement_revisions (ticket_id) WHERE revision_status = 'WAITING_CUSTOMER';

DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM public.tickets t
        WHERE t.mission_type_id IS NOT NULL
          AND NOT EXISTS (
              SELECT 1 FROM public.ticket_requirement_revisions r
              WHERE r.ticket_id = t.id AND r.revision_status = 'APPLIED'
          )
    ) THEN
        RAISE EXCEPTION 'Resolve legacy tickets with a mission type but no APPLIED revision before migrating C1';
    END IF;
    IF EXISTS (
        SELECT 1 FROM public.tickets
        WHERE mission_status NOT IN ('DEFINED', 'PLANNED', 'ASSESSED', 'APPROVED', 'IN_FLIGHT',
                                     'ON_HOLD', 'COMPLETED', 'ABORTED', 'CANCELLED', 'NOT_COMPLETED')
           OR (mission_status IS NOT NULL AND ticket_type <> 'MISSION_REQUEST')
    ) THEN
        RAISE EXCEPTION 'Resolve unrecognized or inconsistent legacy mission statuses before migrating C1';
    END IF;
END $$;

UPDATE public.ticket_requirement_revisions r
SET mission_type_id = t.mission_type_id
FROM public.tickets t
WHERE t.id = r.ticket_id AND r.revision_status = 'APPLIED'
  AND r.mission_type_id IS NULL AND t.mission_type_id IS NOT NULL;

-- Keep the previous values in the audit trail when consolidating ticket state.
INSERT INTO public.audit_events
    (id, ticket_id, entity_type, entity_key, action_code, before_data, occurred_at)
SELECT gen_random_uuid(), id, 'TICKET', id::text, 'MIGRATE_MISSION_FIELDS',
       jsonb_build_object('status', status, 'mission_status', mission_status, 'mission_type_id', mission_type_id),
       CURRENT_TIMESTAMP
FROM public.tickets
WHERE mission_status IS NOT NULL OR mission_type_id IS NOT NULL;

UPDATE public.tickets t
SET status = CASE
    WHEN t.mission_status = 'DEFINED' AND NOT EXISTS (
        SELECT 1 FROM public.flight_records r WHERE r.ticket_id = t.id
    ) THEN 'DEFINED'
    ELSE 'IN_PROGRESS'
END
WHERE t.mission_status IS NOT NULL AND t.status NOT IN ('RESOLVED', 'CLOSED');

ALTER TABLE public.tickets
    DROP COLUMN mission_type_id,
    DROP COLUMN mission_status,
    ADD CONSTRAINT ck_ticket_status
        CHECK (status IN ('DRAFT', 'SUBMITTED', 'NEEDS_INFORMATION', 'DEFINED', 'IN_PROGRESS', 'RESOLVED', 'CLOSED'));

ALTER TABLE public.flight_records
    ADD COLUMN scope_geojson JSONB,
    ADD COLUMN scope_area_m2 NUMERIC,
    ADD COLUMN created_by UUID REFERENCES public.user_accounts (id),
    ADD COLUMN creation_reason TEXT;

-- The first saved plan supplies the creator and the original scope of a legacy follow-up.
UPDATE public.flight_records r
SET created_by = first_plan.planned_by,
    scope_geojson = CASE WHEN r.previous_record_id IS NOT NULL THEN first_plan.work_area_geojson END,
    scope_area_m2 = CASE WHEN r.previous_record_id IS NOT NULL THEN first_plan.work_area_m2 END
FROM (
    SELECT DISTINCT ON (record_id) record_id, planned_by, work_area_geojson, work_area_m2
    FROM public.flight_plan_versions
    ORDER BY record_id, plan_version
) first_plan
WHERE first_plan.record_id = r.id;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM public.flight_records WHERE created_by IS NULL) THEN
        RAISE EXCEPTION 'Resolve legacy flight records without a first saved plan before migrating C1';
    END IF;
END $$;

ALTER TABLE public.flight_records
    ALTER COLUMN created_by SET NOT NULL,
    ADD CONSTRAINT ck_flight_record_follow_up_scope
        CHECK (previous_record_id IS NULL OR (scope_geojson IS NOT NULL AND scope_geojson <> 'null'::jsonb));

ALTER TABLE public.planning_runs
    ADD COLUMN previous_record_id UUID,
    ADD COLUMN draft_scope_geojson JSONB,
    ADD COLUMN draft_scope_area_m2 NUMERIC,
    ADD CONSTRAINT fk_planning_runs_previous_record
        FOREIGN KEY (ticket_id, previous_record_id) REFERENCES public.flight_records (ticket_id, id);
