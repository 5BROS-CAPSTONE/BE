-- Chạy MỘT LẦN trong SQL Editor của một project Supabase mới (ví dụ Staging), trước lần
-- khởi động backend đầu tiên. Production đã chạy rồi, không chạy lại.
--
-- Migration Flyway cấp quyền và tạo policy RLS cho role fivebros_backend, nên role này phải có
-- trước. Backend vẫn đăng nhập bằng user postgres.<project-ref>; role ở đây không cần mật khẩu.
-- Schema app giữ bảng lịch sử của Flyway (app.flyway_schema_history).

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'fivebros_backend') THEN
        CREATE ROLE fivebros_backend NOLOGIN;
    END IF;
END $$;

CREATE SCHEMA IF NOT EXISTS app;
