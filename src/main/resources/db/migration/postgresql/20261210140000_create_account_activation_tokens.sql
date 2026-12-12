-- AUTH-02: Admin không tự đặt mật khẩu cho khách hàng. Hệ thống sinh link kích hoạt dùng một lần,
-- Admin gửi link cho khách, khách tự đặt mật khẩu. Chỉ lưu SHA-256 của token, không lưu token gốc.
-- Cùng link này dùng để khách đặt lại mật khẩu khi quên.
CREATE TABLE public.account_activation_tokens (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES public.customer_profiles (user_id),
    token_hash VARCHAR(64) NOT NULL,
    created_by UUID NOT NULL REFERENCES public.user_accounts (id),
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    used_at TIMESTAMPTZ,
    CONSTRAINT uq_account_activation_tokens_hash UNIQUE (token_hash),
    CONSTRAINT ck_account_activation_tokens_expiry CHECK (expires_at > created_at),
    CONSTRAINT ck_account_activation_tokens_used CHECK (used_at IS NULL OR used_at >= created_at)
);

-- Mỗi khách chỉ có tối đa một link còn dùng được; cấp link mới thì xoá link cũ chưa dùng.
CREATE UNIQUE INDEX uq_account_activation_tokens_open
    ON public.account_activation_tokens (user_id) WHERE used_at IS NULL;
CREATE INDEX ix_account_activation_tokens_used
    ON public.account_activation_tokens (user_id) WHERE used_at IS NOT NULL;

REVOKE ALL ON TABLE public.account_activation_tokens FROM PUBLIC;
DO $$
DECLARE
    role_name TEXT;
BEGIN
    FOREACH role_name IN ARRAY ARRAY['anon', 'authenticated', 'service_role'] LOOP
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = role_name) THEN
            EXECUTE format('REVOKE ALL ON TABLE public.account_activation_tokens FROM %I', role_name);
        END IF;
    END LOOP;
END $$;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.account_activation_tokens TO fivebros_backend;
ALTER TABLE public.account_activation_tokens ENABLE ROW LEVEL SECURITY;
CREATE POLICY backend_access ON public.account_activation_tokens
    FOR ALL TO fivebros_backend USING (true) WITH CHECK (true);
ALTER TABLE public.account_activation_tokens FORCE ROW LEVEL SECURITY;
