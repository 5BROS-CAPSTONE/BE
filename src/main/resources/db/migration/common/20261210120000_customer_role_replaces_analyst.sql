-- TECH-08: phân tích hệ thống có 6 vai trò gồm Customer và không có Data Analyst.
-- Tài khoản đang mang ANALYST (nếu có) bị khoá và thu hồi phiên thay vì xoá, để giữ lịch sử;
-- Admin cấp lại vai trò đúng rồi mở khoá nếu cần.

UPDATE public.auth_sessions
SET revoked_at = CURRENT_TIMESTAMP
WHERE revoked_at IS NULL
  AND user_id IN (SELECT user_id FROM public.user_roles WHERE role = 'ANALYST');

UPDATE public.user_accounts
SET status = 'DISABLED', updated_at = CURRENT_TIMESTAMP, version = version + 1
WHERE id IN (SELECT user_id FROM public.user_roles WHERE role = 'ANALYST');

DELETE FROM public.user_roles WHERE role = 'ANALYST';

ALTER TABLE public.user_roles DROP CONSTRAINT ck_user_roles_known_role;
ALTER TABLE public.user_roles ADD CONSTRAINT ck_user_roles_known_role
    CHECK (role IN ('ADMIN', 'MANAGER', 'EXPERT', 'OPERATOR', 'TECHNICIAN', 'CUSTOMER'));
