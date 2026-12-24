-- S7 keeps the customer on the ticket. Existing Farm references remain for legacy requests.
ALTER TABLE public.field_requests ALTER COLUMN farm_id DROP NOT NULL;
