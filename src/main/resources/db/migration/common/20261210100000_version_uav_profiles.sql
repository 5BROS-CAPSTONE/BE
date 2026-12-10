-- Separate immutable technical revisions from the logical fleet profile.
CREATE TABLE public.uav_profile_versions (
    id UUID PRIMARY KEY,
    uav_profile_id UUID NOT NULL REFERENCES public.uav_profiles(id) ON DELETE CASCADE,
    version_no INTEGER NOT NULL CHECK (version_no > 0),
    created_by UUID NOT NULL REFERENCES public.user_accounts(id),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    change_reason TEXT,
    empty_weight_kg NUMERIC(18, 6),
    max_takeoff_weight_kg NUMERIC(18, 6),
    max_payload_kg NUMERIC(18, 6),
    battery_capacity_ah NUMERIC(18, 6),
    battery_energy_wh NUMERIC(18, 6),
    max_wind_speed_mps NUMERIC(18, 6),
    min_operating_temperature_c NUMERIC(18, 6),
    max_operating_temperature_c NUMERIC(18, 6),
    max_speed_mps NUMERIC(18, 6),
    max_flight_time_minutes NUMERIC(18, 6),
    reserve_energy_wh NUMERIC(18, 6),
    energy_consumption_wh_per_km NUMERIC(18, 6),
    battery_count INTEGER NOT NULL,
    source_url VARCHAR(2000),
    source_accessed_on DATE,
    source_recorded_by VARCHAR(160),
    data_status VARCHAR(24) NOT NULL,
    operating_width_m NUMERIC,
    verified_by UUID REFERENCES public.user_accounts(id),
    verified_at TIMESTAMP WITH TIME ZONE,
    CONSTRAINT uq_uav_profile_version_no UNIQUE (uav_profile_id, version_no),
    CONSTRAINT uq_uav_profile_version_owner UNIQUE (uav_profile_id, id),
    CONSTRAINT ck_uv_profile_battery_count CHECK (battery_count > 0),
    CONSTRAINT ck_uv_profile_data_status CHECK (data_status IN ('UNVERIFIED', 'VERIFIED', 'DATASHEET_INCOMPLETE')),
    CONSTRAINT ck_uv_empty_weight_kg CHECK (empty_weight_kg IS NULL OR empty_weight_kg > 0),
    CONSTRAINT ck_uv_max_takeoff_weight_kg CHECK (max_takeoff_weight_kg IS NULL OR max_takeoff_weight_kg > 0),
    CONSTRAINT ck_uv_max_payload_kg CHECK (max_payload_kg IS NULL OR max_payload_kg >= 0),
    CONSTRAINT ck_uv_battery_capacity_ah CHECK (battery_capacity_ah IS NULL OR battery_capacity_ah > 0),
    CONSTRAINT ck_uv_battery_energy_wh CHECK (battery_energy_wh IS NULL OR battery_energy_wh > 0),
    CONSTRAINT ck_uv_max_wind_speed_mps CHECK (max_wind_speed_mps IS NULL OR max_wind_speed_mps >= 0),
    CONSTRAINT ck_uv_max_speed_mps CHECK (max_speed_mps IS NULL OR max_speed_mps > 0),
    CONSTRAINT ck_uv_max_flight_time_minutes CHECK (max_flight_time_minutes IS NULL OR max_flight_time_minutes > 0),
    CONSTRAINT ck_uv_reserve_energy_wh CHECK (reserve_energy_wh IS NULL OR reserve_energy_wh >= 0),
    CONSTRAINT ck_uv_energy_consumption_wh_per_km CHECK (energy_consumption_wh_per_km IS NULL OR energy_consumption_wh_per_km > 0),
    CONSTRAINT ck_uv_temperature_absolute CHECK (
        (min_operating_temperature_c IS NULL OR min_operating_temperature_c >= -273.15)
        AND (max_operating_temperature_c IS NULL OR max_operating_temperature_c >= -273.15)),
    CONSTRAINT ck_uv_temperature_range CHECK (
        min_operating_temperature_c IS NULL OR max_operating_temperature_c IS NULL
        OR min_operating_temperature_c <= max_operating_temperature_c),
    CONSTRAINT ck_uv_empty_weight CHECK (
        empty_weight_kg IS NULL OR max_takeoff_weight_kg IS NULL OR empty_weight_kg <= max_takeoff_weight_kg),
    CONSTRAINT ck_uv_payload CHECK (
        max_payload_kg IS NULL OR max_takeoff_weight_kg IS NULL OR max_payload_kg <= max_takeoff_weight_kg)
);

-- A deterministic v1 ID lets existing capabilities retain their source version during backfill.
INSERT INTO public.uav_profile_versions (
    id, uav_profile_id, version_no, created_by, created_at,
    empty_weight_kg, max_takeoff_weight_kg, max_payload_kg, battery_capacity_ah, battery_energy_wh, max_wind_speed_mps, min_operating_temperature_c,
    max_operating_temperature_c, max_speed_mps, max_flight_time_minutes, reserve_energy_wh, energy_consumption_wh_per_km, battery_count, source_url,
    source_accessed_on, source_recorded_by, data_status, operating_width_m, verified_by, verified_at
)
SELECT id, id, 1, updated_by, updated_at,
    empty_weight_kg, max_takeoff_weight_kg, max_payload_kg, battery_capacity_ah, battery_energy_wh, max_wind_speed_mps, min_operating_temperature_c,
    max_operating_temperature_c, max_speed_mps, max_flight_time_minutes, reserve_energy_wh, energy_consumption_wh_per_km, battery_count, source_url,
    source_accessed_on, source_recorded_by, data_status, operating_width_m, verified_by, verified_at
FROM public.uav_profiles;

ALTER TABLE public.uav_profiles ADD COLUMN current_version_id UUID;
UPDATE public.uav_profiles SET current_version_id = id;
ALTER TABLE public.uav_profiles ADD CONSTRAINT fk_uav_profiles_current_version
    FOREIGN KEY (id, current_version_id) REFERENCES public.uav_profile_versions(uav_profile_id, id);

ALTER TABLE public.uav_profile_capabilities RENAME TO uav_profile_capabilities_legacy;
CREATE TABLE public.uav_profile_capabilities (
    uav_profile_version_id UUID NOT NULL REFERENCES public.uav_profile_versions(id) ON DELETE CASCADE,
    capability VARCHAR(64) NOT NULL CHECK (LENGTH(TRIM(capability)) > 0),
    PRIMARY KEY (uav_profile_version_id, capability)
);
INSERT INTO public.uav_profile_capabilities (uav_profile_version_id, capability)
SELECT uav_profile_id, capability FROM public.uav_profile_capabilities_legacy;
DROP TABLE public.uav_profile_capabilities_legacy;

ALTER TABLE public.uav_profiles DROP CONSTRAINT ck_uav_profile_battery_count;
ALTER TABLE public.uav_profiles DROP CONSTRAINT ck_uav_profile_data_status;
ALTER TABLE public.uav_profiles DROP CONSTRAINT ck_uav_empty_weight_kg;
ALTER TABLE public.uav_profiles DROP CONSTRAINT ck_uav_max_takeoff_weight_kg;
ALTER TABLE public.uav_profiles DROP CONSTRAINT ck_uav_max_payload_kg;
ALTER TABLE public.uav_profiles DROP CONSTRAINT ck_uav_battery_capacity_ah;
ALTER TABLE public.uav_profiles DROP CONSTRAINT ck_uav_battery_energy_wh;
ALTER TABLE public.uav_profiles DROP CONSTRAINT ck_uav_max_wind_speed_mps;
ALTER TABLE public.uav_profiles DROP CONSTRAINT ck_uav_max_speed_mps;
ALTER TABLE public.uav_profiles DROP CONSTRAINT ck_uav_max_flight_time_minutes;
ALTER TABLE public.uav_profiles DROP CONSTRAINT ck_uav_reserve_energy_wh;
ALTER TABLE public.uav_profiles DROP CONSTRAINT ck_uav_energy_consumption_wh_per_km;
ALTER TABLE public.uav_profiles DROP CONSTRAINT ck_uav_temperature_absolute;
ALTER TABLE public.uav_profiles DROP CONSTRAINT ck_uav_temperature_range;
ALTER TABLE public.uav_profiles DROP CONSTRAINT ck_uav_empty_weight;
ALTER TABLE public.uav_profiles DROP CONSTRAINT ck_uav_payload;

ALTER TABLE public.uav_profiles DROP COLUMN empty_weight_kg;
ALTER TABLE public.uav_profiles DROP COLUMN max_takeoff_weight_kg;
ALTER TABLE public.uav_profiles DROP COLUMN max_payload_kg;
ALTER TABLE public.uav_profiles DROP COLUMN battery_capacity_ah;
ALTER TABLE public.uav_profiles DROP COLUMN battery_energy_wh;
ALTER TABLE public.uav_profiles DROP COLUMN max_wind_speed_mps;
ALTER TABLE public.uav_profiles DROP COLUMN min_operating_temperature_c;
ALTER TABLE public.uav_profiles DROP COLUMN max_operating_temperature_c;
ALTER TABLE public.uav_profiles DROP COLUMN max_speed_mps;
ALTER TABLE public.uav_profiles DROP COLUMN max_flight_time_minutes;
ALTER TABLE public.uav_profiles DROP COLUMN reserve_energy_wh;
ALTER TABLE public.uav_profiles DROP COLUMN energy_consumption_wh_per_km;
ALTER TABLE public.uav_profiles DROP COLUMN battery_count;
ALTER TABLE public.uav_profiles DROP COLUMN source_url;
ALTER TABLE public.uav_profiles DROP COLUMN source_accessed_on;
ALTER TABLE public.uav_profiles DROP COLUMN source_recorded_by;
ALTER TABLE public.uav_profiles DROP COLUMN data_status;
ALTER TABLE public.uav_profiles DROP COLUMN operating_width_m;
ALTER TABLE public.uav_profiles DROP COLUMN verified_by;
ALTER TABLE public.uav_profiles DROP COLUMN verified_at;
