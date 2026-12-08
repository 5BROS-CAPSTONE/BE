-- ERD V3 (5BROS_ERD_V3.drawio): bổ sung cột mới cho 4 bảng đã có (farms, fields, uav_profiles, drones).
-- Chạy được cả trên H2 lẫn PostgreSQL. Dùng IF NOT EXISTS vì farms.address_text đã được thêm tay
-- trên Supabase mà không qua Flyway.

-- farms
ALTER TABLE public.farms ADD COLUMN IF NOT EXISTS address_text VARCHAR;
ALTER TABLE public.farms ADD COLUMN IF NOT EXISTS deactivated_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE public.farms ADD COLUMN IF NOT EXISTS deactivated_by UUID
    CONSTRAINT fk_farms_deactivated_by REFERENCES public.user_accounts(id);

-- fields
ALTER TABLE public.fields ADD COLUMN IF NOT EXISTS address_text TEXT;
ALTER TABLE public.fields ADD COLUMN IF NOT EXISTS verified_by UUID
    CONSTRAINT fk_fields_verified_by REFERENCES public.user_accounts(id);
ALTER TABLE public.fields ADD COLUMN IF NOT EXISTS verified_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE public.fields ADD COLUMN IF NOT EXISTS deactivated_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE public.fields ADD COLUMN IF NOT EXISTS deactivated_by UUID
    CONSTRAINT fk_fields_deactivated_by REFERENCES public.user_accounts(id);

-- uav_profiles
ALTER TABLE public.uav_profiles ADD COLUMN IF NOT EXISTS operating_width_m NUMERIC;
ALTER TABLE public.uav_profiles ADD COLUMN IF NOT EXISTS deactivated_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE public.uav_profiles ADD COLUMN IF NOT EXISTS verified_by UUID
    CONSTRAINT fk_uav_profiles_verified_by REFERENCES public.user_accounts(id);
ALTER TABLE public.uav_profiles ADD COLUMN IF NOT EXISTS verified_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE public.uav_profiles ADD COLUMN IF NOT EXISTS deactivated_by UUID
    CONSTRAINT fk_uav_profiles_deactivated_by REFERENCES public.user_accounts(id);
ALTER TABLE public.uav_profiles ADD COLUMN IF NOT EXISTS deactivation_reason TEXT;

-- drones: ERD nới status lên VARCHAR(24) và thêm thông tin ngừng hoạt động / thải loại.
ALTER TABLE public.drones ALTER COLUMN status SET DATA TYPE VARCHAR(24);
ALTER TABLE public.drones ADD COLUMN IF NOT EXISTS unavailable_reason_code TEXT;
ALTER TABLE public.drones ADD COLUMN IF NOT EXISTS unavailable_reason_detail TEXT;
ALTER TABLE public.drones ADD COLUMN IF NOT EXISTS status_changed_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE public.drones ADD COLUMN IF NOT EXISTS retired_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE public.drones ADD COLUMN IF NOT EXISTS retired_by UUID
    CONSTRAINT fk_drones_retired_by REFERENCES public.user_accounts(id);
ALTER TABLE public.drones ADD COLUMN IF NOT EXISTS retirement_reason TEXT;
