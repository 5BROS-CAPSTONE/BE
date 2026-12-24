-- CFG-03: mỗi lần Expert lưu thiết lập vận hành là một phiên bản mới, kèm lý do để người sau hiểu vì sao đổi.
ALTER TABLE public.operating_config_versions ADD COLUMN reason VARCHAR(300);
