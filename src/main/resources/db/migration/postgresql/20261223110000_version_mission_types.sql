-- CFG-01, CFG-02: Admin sửa loại nhiệm vụ, Expert sửa năng lực drone cần có trên cùng một dòng.
-- version để người lưu sau không ghi đè mất thay đổi của người lưu trước.
ALTER TABLE public.mission_types ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
