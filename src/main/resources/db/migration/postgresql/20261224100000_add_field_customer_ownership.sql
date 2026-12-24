ALTER TABLE public.fields
    ADD COLUMN customer_id UUID REFERENCES public.user_accounts(id),
    ALTER COLUMN farm_id DROP NOT NULL;

-- Keep unresolved legacy rows until their ownership can be identified.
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
WHERE f.farm_id = o.farm_id
  AND EXISTS (SELECT 1 FROM public.user_roles r WHERE r.user_id = o.customer_id AND r.role = 'CUSTOMER');

ALTER TABLE public.fields
    ADD CONSTRAINT ck_fields_owner_reference CHECK (customer_id IS NOT NULL OR farm_id IS NOT NULL);

CREATE INDEX idx_fields_customer_created
    ON public.fields (customer_id, created_at DESC, id) WHERE customer_id IS NOT NULL;
