-- REQ-01: mã phiếu ngắn, dễ đọc: NV-000123 cho phiếu nhiệm vụ, CD-000045 cho phiếu cánh đồng.
-- Phiếu đã có giữ nguyên mã TKT cũ. Số có thể nhảy cách khi một lần tạo phiếu bị lỗi.
CREATE SEQUENCE public.mission_ticket_code_seq;
CREATE SEQUENCE public.field_ticket_code_seq;

REVOKE ALL ON SEQUENCE public.mission_ticket_code_seq, public.field_ticket_code_seq FROM PUBLIC;
DO $$
DECLARE
    client_role TEXT;
BEGIN
    FOREACH client_role IN ARRAY ARRAY['anon', 'authenticated', 'service_role'] LOOP
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = client_role) THEN
            EXECUTE format(
                'REVOKE ALL ON SEQUENCE public.mission_ticket_code_seq, public.field_ticket_code_seq FROM %I',
                client_role);
        END IF;
    END LOOP;
END $$;
GRANT USAGE ON SEQUENCE public.mission_ticket_code_seq, public.field_ticket_code_seq TO fivebros_backend;
