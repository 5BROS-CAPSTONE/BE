CREATE TABLE public.internal_notifications (
    id UUID PRIMARY KEY,
    recipient_id UUID NOT NULL REFERENCES public.user_accounts (id),
    event_code TEXT NOT NULL,
    ticket_id UUID REFERENCES public.tickets (id),
    record_id UUID REFERENCES public.flight_records (id),
    assessment_id UUID REFERENCES public.flight_assessments (id),
    message TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    read_at TIMESTAMPTZ,
    CONSTRAINT fk_internal_notification_ticket_record
        FOREIGN KEY (ticket_id, record_id) REFERENCES public.flight_records (ticket_id, id)
);

CREATE FUNCTION public.check_internal_notification_scope() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.assessment_id IS NOT NULL AND (NEW.ticket_id IS NOT NULL OR NEW.record_id IS NOT NULL)
       AND NOT EXISTS (
           SELECT 1
           FROM public.flight_assessments a
           JOIN public.flight_records r ON r.id = a.record_id
           WHERE a.id = NEW.assessment_id
             AND (NEW.record_id IS NULL OR NEW.record_id = r.id)
             AND (NEW.ticket_id IS NULL OR NEW.ticket_id = r.ticket_id)
       ) THEN
        RAISE EXCEPTION 'Internal notification links must refer to the same flight record and ticket'
            USING ERRCODE = '23514', CONSTRAINT = 'ck_internal_notification_scope';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER check_internal_notification_scope
    BEFORE INSERT OR UPDATE OF ticket_id, record_id, assessment_id ON public.internal_notifications
    FOR EACH ROW EXECUTE FUNCTION public.check_internal_notification_scope();

CREATE INDEX ix_internal_notifications_recipient_created
    ON public.internal_notifications (recipient_id, created_at DESC);

REVOKE ALL ON TABLE public.internal_notifications FROM PUBLIC;
DO $$
DECLARE
    role_name TEXT;
BEGIN
    FOREACH role_name IN ARRAY ARRAY['anon', 'authenticated', 'service_role'] LOOP
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = role_name) THEN
            EXECUTE format('REVOKE ALL ON TABLE public.internal_notifications FROM %I', role_name);
        END IF;
    END LOOP;
END $$;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.internal_notifications TO fivebros_backend;
ALTER TABLE public.internal_notifications ENABLE ROW LEVEL SECURITY;
CREATE POLICY backend_access ON public.internal_notifications
    FOR ALL TO fivebros_backend USING (true) WITH CHECK (true);
ALTER TABLE public.internal_notifications FORCE ROW LEVEL SECURITY;
