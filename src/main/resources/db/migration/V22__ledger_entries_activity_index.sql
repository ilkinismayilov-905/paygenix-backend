-- T-127: composite index matching findActivity's account filter and newest-first sort; replaces the single-column prefix.
CREATE INDEX idx_ledger_entries_account_created_id
    ON public.ledger_entries USING btree (account_id, created_at DESC, id DESC);
DROP INDEX public.idx_ledger_entries_account_id;
