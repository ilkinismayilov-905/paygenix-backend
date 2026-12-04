-- T-139: forgot-PIN recovery requires password or Google re-authentication after the email OTP.
ALTER TABLE public.onboarding_change_pin DROP CONSTRAINT onboarding_change_pin_step_check;
ALTER TABLE public.onboarding_change_pin ADD CONSTRAINT onboarding_change_pin_step_check
    CHECK (step IN ('OTP_SENT', 'OTP_VERIFIED', 'REAUTHENTICATED', 'COMPLETED'));
