-- H2 does not run the PostgreSQL ERD V3 migration. Add the tables mapped by the fleet module.
CREATE TABLE public.batteries (
    id UUID PRIMARY KEY,
    serial_number TEXT NOT NULL UNIQUE,
    nominal_capacity_ah NUMERIC NOT NULL CHECK (nominal_capacity_ah > 0),
    uav_profile_id UUID NOT NULL REFERENCES public.uav_profiles(id),
    first_used_on DATE NOT NULL,
    external_source_key TEXT,
    created_by UUID NOT NULL REFERENCES public.user_accounts(id),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_by UUID NOT NULL REFERENCES public.user_accounts(id),
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    deactivated_at TIMESTAMP WITH TIME ZONE,
    deactivated_by UUID REFERENCES public.user_accounts(id)
);

CREATE TABLE public.drone_maintenance_periods (
    id UUID PRIMARY KEY,
    drone_id UUID NOT NULL REFERENCES public.drones(id),
    opened_by UUID NOT NULL REFERENCES public.user_accounts(id),
    started_at TIMESTAMP WITH TIME ZONE NOT NULL,
    closed_by UUID REFERENCES public.user_accounts(id),
    ended_at TIMESTAMP WITH TIME ZONE,
    maintenance_status VARCHAR(32) NOT NULL,
    work_description TEXT NOT NULL,
    maintenance_notes TEXT,
    close_reason TEXT,
    recorded_at TIMESTAMP WITH TIME ZONE NOT NULL,
    closed_at TIMESTAMP WITH TIME ZONE,
    required_battery_count_at_close INTEGER,
    installed_battery_count_at_close INTEGER,
    open_drone_id UUID GENERATED ALWAYS AS (CASE WHEN maintenance_status = 'OPEN' THEN drone_id END),
    CONSTRAINT uq_open_drone_maintenance UNIQUE (open_drone_id),
    CONSTRAINT ck_maintenance_incomplete_reason
        CHECK (maintenance_status <> 'INCOMPLETE' OR COALESCE(TRIM(close_reason), '') <> '')
);
