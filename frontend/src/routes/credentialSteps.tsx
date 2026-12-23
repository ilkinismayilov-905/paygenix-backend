import { zodResolver } from '@hookform/resolvers/zod'
import { useState } from 'react'
import { useForm, useWatch } from 'react-hook-form'
import { z } from 'zod'
import { t, type MessageKey } from '../i18n'
import { Button, TextField } from '../ui'

const bytes = (s: string) => new TextEncoder().encode(s).length
const codeSchema = z.object({ otp: z.string().transform((v) => v.replace(/\s/g, '')).pipe(z.string().regex(/^\d{6}$/, t('signUp.codeInvalid'))) })

/** The emailed code (sign-up, password reset). */
export function CodeStep({ intro, onSubmit, onResend, onBack }:
  { intro: string; onSubmit: (otp: string) => Promise<void>; onResend: () => Promise<void>; onBack: () => void }) {
  const [resending, setResending] = useState(false)
  const { register, handleSubmit, formState: { errors, isSubmitting } } = useForm({ resolver: zodResolver(codeSchema) })
  return (
    <form className="auth-form" noValidate onSubmit={handleSubmit((f) => onSubmit(f.otp))}>
      {/* SEC-23: an email that already has an account gets a reminder instead of a code, and the page must not tell. */}
      <p className="muted">{intro}</p>
      <TextField label={t('signUp.code')} inputMode="numeric" autoComplete="one-time-code" autoFocus
        error={errors.otp?.message} {...register('otp')} />
      <Button type="submit" block loading={isSubmitting}>{t('signUp.continue')}</Button>
      <Button variant="ghost" block loading={resending}
        onClick={() => { setResending(true); void onResend().finally(() => setResending(false)) }}>{t('signUp.resend')}</Button>
      <Button variant="ghost" block onClick={onBack}>{t('signUp.otherEmail')}</Button>
    </form>
  )
}

// Mirrors the backend rules: password 8+ characters, not blank, and at most 72 UTF-8 bytes (bcrypt).
const passwordRules = [
  { key: 'signUp.ruleLength', ok: (p: string) => p.length >= 8 && p.trim() !== '' },
  { key: 'signUp.ruleBytes', ok: (p: string) => p.length > 0 && bytes(p) <= 72 },
] as const

/** A new password with its rules (sign-up, reset, change). */
export function NewPasswordStep({ submit, onSubmit }: { submit: MessageKey; onSubmit: (password: string) => void | Promise<void> }) {
  const [shown, setShown] = useState(false)
  const [tried, setTried] = useState(0) // submit attempts; re-keys the alert so each one is announced
  const { register, handleSubmit, control, setFocus, formState: { isSubmitting } } = useForm({ defaultValues: { password: '' } })
  const password = useWatch({ control, name: 'password' })
  const valid = passwordRules.every((r) => r.ok(password))
  const toggle = (
    <button type="button" className="link" aria-pressed={shown} onClick={() => setShown((v) => !v)}>
      {t(shown ? 'signUp.hide' : 'signUp.show')}
    </button>
  )
  // The checklist is the hint, so screen readers hear it with the field; it updates as the user types.
  const rules = (
    <ul className="rules">
      {passwordRules.map((r) => (
        <li key={r.key} className={r.ok(password) ? 'rule-ok' : tried > 0 ? 'rule-bad' : undefined}>
          <span aria-hidden="true">{r.ok(password) ? '✓' : '•'}</span> {t(r.key)}{' '}
          <span className="sr-only">{r.ok(password) ? t('signUp.ruleMet') : t('signUp.ruleNotMet')}</span>
        </li>
      ))}
    </ul>
  )
  return (
    <form className="auth-form" noValidate onSubmit={handleSubmit((f) => {
      setTried((n) => n + 1)
      if (valid) return onSubmit(f.password)
      setFocus('password')
    })}>
      <TextField label={t('signUp.password')} type={shown ? 'text' : 'password'} autoComplete="new-password" autoFocus
        suffix={toggle} hint={rules} aria-invalid={tried > 0 && !valid ? true : undefined} {...register('password')} />
      {tried > 0 && !valid && <p key={tried} role="alert" className="sr-only">{t('signUp.passwordRulesUnmet')}</p>}
      <Button type="submit" block loading={isSubmitting}>{t(submit)}</Button>
    </form>
  )
}

