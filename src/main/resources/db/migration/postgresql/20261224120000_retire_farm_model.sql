-- Account for assignments added since the first S7 migration.
WITH owners AS (
    SELECT farm_id, MIN(customer_id::text)::uuid AS customer_id
    FROM public.farm_assignments
    WHERE ended_at IS NULL
    GROUP BY farm_id
    HAVING COUNT(DISTINCT customer_id) = 1
)
UPDATE public.fields f
SET customer_id = o.customer_id
FROM owners o
WHERE f.customer_id IS NULL AND f.farm_id = o.farm_id
  AND EXISTS (SELECT 1 FROM public.user_roles r WHERE r.user_id = o.customer_id AND r.role = 'CUSTOMER');

-- Preserve the retired records and original links outside the API schema.
CREATE TABLE app.archived_farms AS TABLE public.farms;
CREATE TABLE app.archived_farm_assignments AS TABLE public.farm_assignments;
CREATE TABLE app.archived_field_farms AS
    SELECT id AS field_id, farm_id FROM public.fields WHERE farm_id IS NOT NULL;
CREATE TABLE app.archived_field_request_farms AS
    SELECT ticket_id, farm_id FROM public.field_requests WHERE farm_id IS NOT NULL;

ALTER TABLE public.fields DROP CONSTRAINT ck_fields_owner_reference, DROP COLUMN farm_id;
-- Existing fields with no proven owner stay available for manual reconciliation.
ALTER TABLE public.fields ADD CONSTRAINT ck_fields_customer_required CHECK (customer_id IS NOT NULL) NOT VALID;
ALTER TABLE public.field_requests DROP COLUMN farm_id;
DROP TABLE public.farm_assignments;
DROP TABLE public.farms;
