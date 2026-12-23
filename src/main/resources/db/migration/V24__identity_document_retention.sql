-- T-158: the photo of a reviewed identity document is deleted 30 days after the review (Housekeeping); the row keeps
-- the decision without the key. A document waiting for review always has one.
-- The first nightly run after this deploy also deletes the photos of everything reviewed more than 30 days ago.
ALTER TABLE public.kyc_submissions ALTER COLUMN document_key DROP NOT NULL;
ALTER TABLE public.kyc_submissions ADD CONSTRAINT kyc_pending_document
    CHECK (status <> 'PENDING' OR document_key IS NOT NULL);
CREATE INDEX idx_kyc_document_retention ON public.kyc_submissions (reviewed_at) WHERE document_key IS NOT NULL;

-- Privacy text 2 names the personal data version 1 left out. Every user accepts it before the next transfer or payment.
UPDATE public.legal_documents SET is_active = false WHERE type = 'PRIVACY' AND is_active;
INSERT INTO public.legal_documents (type, version, effective_date, is_active, content) VALUES
('PRIVACY', '2', DATE '2026-12-23', true,
'DEMO PRIVACY POLICY (version 2)

Paygenix is a portfolio project, not a real financial service. This text is a demo, not a legal document.

1. What is stored.
- Account: your email address, full name, username, a hash of your password and PIN, and your Google account number if you sign in with Google.
- Profile, if you fill it in: your phone number, date of birth, gender and photo.
- Identity check, if you ask for one: the photo of your identity document, its type and the result of the review.
- Money: your demo cards, transfers, top-ups and phone payments, with the phone numbers you paid for.
- Other: the stories you upload or view, the problem reports you send, the legal texts you accepted, and your sign-in sessions (device and time). Your network address is in the server logs and is counted for up to a day to stop abuse.

2. Why. Only to run the demo: to sign you in, show your account, check your identity when you ask for it, answer your reports and keep the service secure.

3. Who sees it. Administrators of the demo can see your account, profile, transfers, payments and problem reports, and review your identity document. Your data is not sold or shared, except with the services the demo runs on (hosting, email delivery, file storage, and Stripe in test mode for top-ups).

4. How long. The photo of your identity document is deleted 30 days after the review; the result is kept. Other data is kept while the demo runs and may be deleted at any time, for example when the demo resets.

5. Your choice. Please use a test email address and no real personal data, and do not send a real identity document. To have your data removed, contact the project owner.

6. Changes. When this policy changes, you will be asked to accept the new version.')
-- an older row with the same version is replaced by the demo text
ON CONFLICT (type, version) DO UPDATE SET is_active = true, content = EXCLUDED.content, effective_date = EXCLUDED.effective_date;
