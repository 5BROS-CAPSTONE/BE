ALTER TABLE public.tickets
    DROP CONSTRAINT ck_ticket_status,
    ADD COLUMN title TEXT,
    ADD COLUMN current_assignee_id UUID REFERENCES public.user_accounts (id);

UPDATE public.tickets
SET title = COALESCE(NULLIF(btrim(code), ''), id::text),
    current_assignee_id = CASE
        WHEN status = 'DRAFT' THEN created_by
        WHEN status IN ('NEEDS_INFORMATION', 'RESOLVED') THEN customer_id
        WHEN status IN ('SUBMITTED', 'DEFINED', 'IN_PROGRESS') THEN assigned_manager_id
    END,
    status = CASE status
        WHEN 'NEEDS_INFORMATION' THEN 'NEEDS_INFO'
        WHEN 'DEFINED' THEN 'IN_PROGRESS'
        ELSE status
    END;

ALTER TABLE public.tickets
    ALTER COLUMN title SET NOT NULL,
    ADD CONSTRAINT ck_ticket_title CHECK (title ~ '[^[:space:]]'),
    ADD CONSTRAINT ck_ticket_status CHECK (status IN (
        'DRAFT', 'SUBMITTED', 'UNDER_REVIEW', 'NEEDS_INFO', 'IN_PROGRESS',
        'RESOLVED', 'RE_OPEN', 'CLOSED', 'REJECTED', 'CANCELLED'
    ));

ALTER TABLE public.ticket_events
    ADD COLUMN recipient_id UUID REFERENCES public.user_accounts (id);

ALTER TABLE public.field_requests
    ADD COLUMN action TEXT,
    ADD COLUMN target_field_id UUID REFERENCES public.fields (id),
    ADD COLUMN deactivation_reason TEXT;

-- Only the old rows with a recorded newly created field identify their original operation.
UPDATE public.field_requests SET action = 'ADD' WHERE created_field_id IS NOT NULL;

ALTER TABLE public.field_requests ADD CONSTRAINT ck_field_request_action
    CHECK (
        CASE
            WHEN action IS NULL THEN target_field_id IS NULL AND deactivation_reason IS NULL
            WHEN action = 'ADD' THEN target_field_id IS NULL AND deactivation_reason IS NULL
            WHEN action = 'UPDATE' THEN target_field_id IS NOT NULL AND deactivation_reason IS NULL
            WHEN action = 'DEACTIVATE' THEN target_field_id IS NOT NULL
            ELSE false
        END
    );
