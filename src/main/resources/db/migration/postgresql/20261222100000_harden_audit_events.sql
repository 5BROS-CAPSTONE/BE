-- AUTH-05: lưu vai trò của người thao tác tại lúc thao tác và chặn sửa, xoá nhật ký ngay trong database.
-- Dòng cũ để actor_role trống, vì không biết chắc lúc đó người thao tác giữ vai trò nào.
ALTER TABLE public.audit_events ADD COLUMN actor_role TEXT;

CREATE INDEX ix_audit_events_role_occurred ON public.audit_events (actor_role, occurred_at DESC);

REVOKE UPDATE, DELETE ON TABLE public.audit_events FROM fivebros_backend;

-- REVOKE không áp dụng cho chủ bảng, nên cần thêm trigger.
CREATE FUNCTION public.reject_audit_event_change() RETURNS trigger
    LANGUAGE plpgsql
    SET search_path = ''
AS $$
BEGIN
    RAISE EXCEPTION 'audit_events is append-only: % is not allowed', TG_OP USING ERRCODE = 'insufficient_privilege';
END $$;

REVOKE ALL ON FUNCTION public.reject_audit_event_change() FROM PUBLIC;

CREATE TRIGGER audit_events_append_only
    BEFORE UPDATE OR DELETE ON public.audit_events
    FOR EACH ROW EXECUTE FUNCTION public.reject_audit_event_change();
