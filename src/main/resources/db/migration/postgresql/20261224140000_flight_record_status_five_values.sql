-- BS-03: chuyến bay chỉ còn 5 trạng thái. Kết quả đánh giá nằm ở flight_assessments, duyệt có điều kiện nằm ở
-- flight_approvals, nên chuyến chưa cất cánh luôn là PLANNED.
UPDATE public.flight_records SET status = 'PLANNED' WHERE status IN ('ASSESSED', 'APPROVED');
ALTER TABLE public.flight_records ADD CONSTRAINT ck_flight_records_status
    CHECK (status IN ('PLANNED', 'IN_FLIGHT', 'COMPLETED', 'ABORTED', 'CANCELLED'));
