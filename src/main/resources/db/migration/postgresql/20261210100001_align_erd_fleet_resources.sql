-- Preserve explicit ownership. An existing battery without a unique match needs a verified mapping.
ALTER TABLE public.batteries ADD COLUMN uav_profile_id UUID REFERENCES public.uav_profiles(id);
ALTER TABLE public.batteries ADD COLUMN first_used_on DATE;
ALTER TABLE public.batteries ADD COLUMN created_by UUID REFERENCES public.user_accounts(id);
ALTER TABLE public.batteries ADD COLUMN created_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE public.batteries ADD COLUMN updated_by UUID REFERENCES public.user_accounts(id);
ALTER TABLE public.batteries ADD COLUMN updated_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE public.batteries ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE public.batteries ADD COLUMN deactivated_by UUID REFERENCES public.user_accounts(id);

UPDATE public.batteries b
SET uav_profile_id = c.uav_profile_id
FROM public.battery_profile_compatibilities c
WHERE c.battery_id = b.id AND (
    SELECT COUNT(*) FROM public.battery_profile_compatibilities all_matches WHERE all_matches.battery_id = b.id
) = 1;

UPDATE public.batteries b
SET uav_profile_id = d.uav_profile_id
FROM public.drone_battery_installations i JOIN public.drones d ON d.id = i.drone_id
WHERE i.battery_id = b.id AND i.removed_at IS NULL AND b.uav_profile_id IS NULL
  AND NOT EXISTS (SELECT 1 FROM public.battery_profile_compatibilities c WHERE c.battery_id = b.id)
  AND (SELECT COUNT(*) FROM public.drone_battery_installations active
       WHERE active.battery_id = b.id AND active.removed_at IS NULL) = 1;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM public.batteries WHERE uav_profile_id IS NULL)
       OR EXISTS (
           SELECT 1 FROM public.battery_profile_compatibilities c
           JOIN public.batteries b ON b.id = c.battery_id
           WHERE c.uav_profile_id <> b.uav_profile_id
       )
       OR EXISTS (
           SELECT 1 FROM public.drone_battery_installations i
           JOIN public.batteries b ON b.id = i.battery_id
           JOIN public.drones d ON d.id = i.drone_id
           WHERE i.removed_at IS NULL
             AND (b.uav_profile_id <> d.uav_profile_id OR b.deactivated_at IS NOT NULL)
       )
    THEN
        RAISE EXCEPTION 'Resolve ambiguous battery UAV profiles or invalid active installations before migrating S2';
    END IF;
END $$;

ALTER TABLE public.batteries ALTER COLUMN uav_profile_id SET NOT NULL;
-- Legacy creation dates and actors are unknown. Require them on new writes without inventing historical audit data.
ALTER TABLE public.batteries ADD CONSTRAINT ck_battery_registration
    CHECK (first_used_on IS NOT NULL AND created_by IS NOT NULL AND created_at IS NOT NULL
           AND updated_by IS NOT NULL AND updated_at IS NOT NULL) NOT VALID;
ALTER TABLE public.batteries ADD CONSTRAINT ck_battery_positive_capacity CHECK (nominal_capacity_ah > 0);
ALTER TABLE public.batteries DROP COLUMN status;
DROP TABLE public.battery_profile_compatibilities;

CREATE UNIQUE INDEX uq_active_battery_installation
    ON public.drone_battery_installations (battery_id) WHERE removed_at IS NULL;
CREATE UNIQUE INDEX uq_active_drone_battery_slot
    ON public.drone_battery_installations (drone_id, slot_no) WHERE removed_at IS NULL;

UPDATE public.drone_maintenance_periods
SET work_description = CASE WHEN COALESCE(TRIM(work_description), '') = '' THEN reason
                            ELSE work_description || CHR(10) || reason END
WHERE TRIM(reason) <> '' AND reason IS DISTINCT FROM work_description;

UPDATE public.drone_maintenance_periods
SET maintenance_notes = CASE WHEN COALESCE(TRIM(maintenance_notes), '') = '' THEN outcome
                             ELSE maintenance_notes || CHR(10) || outcome END
WHERE COALESCE(TRIM(outcome), '') <> '' AND outcome IS DISTINCT FROM maintenance_notes;

ALTER TABLE public.drone_maintenance_periods DROP COLUMN reason;
ALTER TABLE public.drone_maintenance_periods DROP COLUMN outcome;
ALTER TABLE public.drone_maintenance_periods ADD CONSTRAINT ck_maintenance_incomplete_reason
    CHECK (maintenance_status <> 'INCOMPLETE' OR COALESCE(TRIM(close_reason), '') <> '') NOT VALID;
CREATE UNIQUE INDEX uq_open_drone_maintenance ON public.drone_maintenance_periods (drone_id)
    WHERE maintenance_status = 'OPEN';

-- Historical plans and assessments did not identify their exact revision.
-- Keep those rows updateable. C2/C3 writers must record the revision on new rows.
ALTER TABLE public.flight_plan_versions ADD COLUMN uav_profile_version_id UUID
    REFERENCES public.uav_profile_versions(id);
ALTER TABLE public.flight_assessments ADD COLUMN uav_profile_version_id UUID
    REFERENCES public.uav_profile_versions(id);

REVOKE ALL ON TABLE public.uav_profile_versions, public.uav_profile_capabilities FROM PUBLIC;
DO $$
DECLARE
    role_name TEXT;
BEGIN
    FOREACH role_name IN ARRAY ARRAY['anon', 'authenticated', 'service_role'] LOOP
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = role_name) THEN
            EXECUTE format(
                'REVOKE ALL ON TABLE public.uav_profile_versions, public.uav_profile_capabilities FROM %I',
                role_name);
        END IF;
    END LOOP;
END $$;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.uav_profile_versions, public.uav_profile_capabilities
    TO fivebros_backend;
ALTER TABLE public.uav_profile_versions ENABLE ROW LEVEL SECURITY;
CREATE POLICY backend_access ON public.uav_profile_versions
    FOR ALL TO fivebros_backend USING (true) WITH CHECK (true);
ALTER TABLE public.uav_profile_versions FORCE ROW LEVEL SECURITY;
ALTER TABLE public.uav_profile_capabilities ENABLE ROW LEVEL SECURITY;
CREATE POLICY backend_access ON public.uav_profile_capabilities
    FOR ALL TO fivebros_backend USING (true) WITH CHECK (true);
ALTER TABLE public.uav_profile_capabilities FORCE ROW LEVEL SECURITY;
