-- T-159: locking and unlocking an account is audited like an admin's email change.
ALTER TABLE public.admin_audit_logs DROP CONSTRAINT admin_audit_logs_action_check;
ALTER TABLE public.admin_audit_logs ADD CONSTRAINT admin_audit_logs_action_check
    CHECK (action IN ('EMAIL_CHANGE', 'LOCK', 'UNLOCK'));
