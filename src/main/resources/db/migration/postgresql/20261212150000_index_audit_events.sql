-- AUTH-05: nhật ký thao tác toàn hệ thống. Bảng audit_events có từ ERD V3; chỉ thêm index cho các kiểu lọc
-- của màn Nhật ký (mới nhất trước, theo người thực hiện, theo đối tượng). Không đổi cột.
CREATE INDEX ix_audit_events_occurred_at ON public.audit_events (occurred_at DESC, id DESC);
CREATE INDEX ix_audit_events_actor_occurred ON public.audit_events (actor_id, occurred_at DESC);
CREATE INDEX ix_audit_events_entity ON public.audit_events (entity_type, entity_key, occurred_at DESC);
