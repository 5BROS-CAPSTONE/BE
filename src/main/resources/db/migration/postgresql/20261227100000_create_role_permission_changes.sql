-- AUTH-11: Admin chỉnh quyền của vai trò nhân viên. Bảng chỉ lưu phần khác với mặc định trong Role.java, nên lúc đầu
-- mọi vai trò giữ đúng quyền đang có, và quyền mới thêm vào Role.java sau này vẫn có hiệu lực.
-- Chỉ có dòng cho vai trò được chỉnh; ADMIN và CUSTOMER không có dòng nên luôn theo mặc định.
CREATE TABLE public.role_permission_changes (
    role VARCHAR(32) PRIMARY KEY,
    added VARCHAR(80)[] NOT NULL DEFAULT '{}',
    removed VARCHAR(80)[] NOT NULL DEFAULT '{}',
    updated_by UUID REFERENCES public.user_accounts (id),
    updated_at TIMESTAMPTZ,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT ck_role_permission_changes_role CHECK (role IN ('MANAGER', 'EXPERT', 'OPERATOR', 'TECHNICIAN')),
    CONSTRAINT ck_role_permission_changes_disjoint CHECK (NOT added && removed)
);

INSERT INTO public.role_permission_changes (role) VALUES ('MANAGER'), ('EXPERT'), ('OPERATOR'), ('TECHNICIAN');

REVOKE ALL ON TABLE public.role_permission_changes FROM PUBLIC;
DO $$
DECLARE
    role_name TEXT;
BEGIN
    FOREACH role_name IN ARRAY ARRAY['anon', 'authenticated', 'service_role'] LOOP
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = role_name) THEN
            EXECUTE format('REVOKE ALL ON TABLE public.role_permission_changes FROM %I', role_name);
        END IF;
    END LOOP;
END $$;
-- Backend chỉ đọc và sửa dòng có sẵn, không thêm hay xoá.
GRANT SELECT, UPDATE ON TABLE public.role_permission_changes TO fivebros_backend;
ALTER TABLE public.role_permission_changes ENABLE ROW LEVEL SECURITY;
CREATE POLICY backend_access ON public.role_permission_changes
    FOR ALL TO fivebros_backend USING (true) WITH CHECK (true);
ALTER TABLE public.role_permission_changes FORCE ROW LEVEL SECURITY;
