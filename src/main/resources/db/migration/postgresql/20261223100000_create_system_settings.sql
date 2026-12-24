-- CFG-04: cấu hình của chính phần mềm, chỉ Admin sửa. Bảng luôn có đúng một dòng.
-- Giá trị ban đầu bằng đúng số đang cố định trong code, nên chạy migration này không đổi cách hệ thống hoạt động.
-- Mức tối thiểu và tối đa phải khớp UpdateSystemSettingsRequest.
CREATE TABLE public.system_settings (
    id INTEGER PRIMARY KEY,
    organization_name VARCHAR(160) NOT NULL,
    contact_phone VARCHAR(20),
    contact_email VARCHAR(254),
    session_hours INTEGER NOT NULL,
    login_max_failures INTEGER NOT NULL,
    login_block_minutes INTEGER NOT NULL,
    activation_link_hours INTEGER NOT NULL,
    pdf_max_mb INTEGER NOT NULL,
    maintenance_enabled BOOLEAN NOT NULL,
    maintenance_message VARCHAR(300),
    updated_by UUID REFERENCES public.user_accounts (id),
    updated_at TIMESTAMPTZ NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT ck_system_settings_single_row CHECK (id = 1),
    CONSTRAINT ck_system_settings_name CHECK (btrim(organization_name) <> ''),
    CONSTRAINT ck_system_settings_session CHECK (session_hours BETWEEN 1 AND 24),
    CONSTRAINT ck_system_settings_failures CHECK (login_max_failures BETWEEN 3 AND 10),
    CONSTRAINT ck_system_settings_block CHECK (login_block_minutes BETWEEN 5 AND 120),
    CONSTRAINT ck_system_settings_activation CHECK (activation_link_hours BETWEEN 1 AND 168),
    CONSTRAINT ck_system_settings_pdf CHECK (pdf_max_mb BETWEEN 1 AND 50),
    CONSTRAINT ck_system_settings_maintenance
        CHECK (NOT maintenance_enabled OR btrim(coalesce(maintenance_message, '')) <> '')
);

INSERT INTO public.system_settings (
    id, organization_name, session_hours, login_max_failures, login_block_minutes,
    activation_link_hours, pdf_max_mb, maintenance_enabled, updated_at)
VALUES (1, 'HTX Nông Nghiệp Tháp Mười', 12, 5, 15, 72, 20, FALSE, now());

REVOKE ALL ON TABLE public.system_settings FROM PUBLIC;
DO $$
DECLARE
    role_name TEXT;
BEGIN
    FOREACH role_name IN ARRAY ARRAY['anon', 'authenticated', 'service_role'] LOOP
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = role_name) THEN
            EXECUTE format('REVOKE ALL ON TABLE public.system_settings FROM %I', role_name);
        END IF;
    END LOOP;
END $$;
-- Backend chỉ đọc và sửa dòng có sẵn, không thêm hay xoá.
GRANT SELECT, UPDATE ON TABLE public.system_settings TO fivebros_backend;
ALTER TABLE public.system_settings ENABLE ROW LEVEL SECURITY;
CREATE POLICY backend_access ON public.system_settings
    FOR ALL TO fivebros_backend USING (true) WITH CHECK (true);
ALTER TABLE public.system_settings FORCE ROW LEVEL SECURITY;
