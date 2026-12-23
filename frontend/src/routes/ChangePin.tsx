import { zodResolver } from '@hookform/resolvers/zod'
import { useCallback, useEffect, useRef, useState } from 'react'
import { useForm } from 'react-hook-form'
import { Link, useSearchParams } from 'react-router'
import { z } from 'zod'
import { api, retryAfterMinutes } from '../api/client'
import type { components } from '../api/schema'
import { t, type MessageKey } from '../i18n'
import { Alert, Button, TextField } from '../ui'
import { problemCode } from './money'
import { PinStep } from './PinStep'

type Reauth = NonNullable<components['schemas']['ChangePinStartResponse']['reauth']>

/**
 * T-139:
 * - Normal PIN change: current PIN → new PIN → repeat (PUT /api/v1/change-pin).
 * - Forgot PIN: email code (POST /api/v1/change-pin, /{flowId}/otp) → password or Google re-auth
 *   (/{flowId}/reauth) → new PIN → repeat (/{flowId}/pin), which also clears any PIN lockout.
 */
type Step =
  | 'current'
  | 'newPin'
  | 'newRepeat'
  | 'forgotStart'
  | 'code'
  | 'password'
  | 'google'
  | 'googleRedeeming'
  | 'recoverPin'
  | 'recoverRepeat'
  | 'done'

// After these the recovery flow cannot continue: back to forgotStart for a new code.
const RESTART = new Set(['FLOW_EXPIRED', 'NOT_FOUND', 'TOO_MANY_ATTEMPTS', 'INVALID_STEP', 'PIN_RECOVERY_ON_HOLD'])

const oauthErrors: Record<string, MessageKey> = {
  wrong_google_account: 'changePin.wrongGoogle',
  account_exists: 'changePin.wrongGoogle',
  account_locked: 'oauth.accountLocked',
  flow_expired: 'changePin.expired',
}

// React StrictMode runs effects twice in development; share one redemption per one-time Google re-auth code.
const googleRedemptions = new Map<string, Promise<{ code?: string; error?: string }>>()

function redeemGoogleOnce(flowId: string, oauthCode: string) {
  const key = `${flowId}:${oauthCode}`
  let pending = googleRedemptions.get(key)
  if (!pending) {
    pending = call(() => api.POST('/api/v1/change-pin/{flowId}/reauth', {
      params: { path: { flowId } },
      body: { oauthCode },
    })).finally(() => { setTimeout(() => googleRedemptions.delete(key), 1000) })
    googleRedemptions.set(key, pending)
  }
  return pending
}

function message(code: string | undefined, res?: Response): string {
  switch (code) {
    case 'INVALID_PIN': return t('money.pinWrong')
    case 'PIN_LOCKED': return t('money.pinLocked', { minutes: (res && retryAfterMinutes(res)) ?? 15 })
    case 'PIN_NOT_SET': return t('changePin.notSet')
    case 'OTP_SEND_TOO_FREQUENT': return t('changePin.wait', { minutes: (res && retryAfterMinutes(res)) ?? 1 })
    case 'INVALID_OTP': return t('signUp.codeWrong')
    case 'OTP_EXPIRED': return t('signUp.codeExpired')
    case 'TOO_MANY_ATTEMPTS': return t('changePin.tooMany')
    case 'INVALID_PASSWORD': return t('changePin.passwordWrong')
    case 'INVALID_REAUTH': return t('changePin.reauthInvalid')
    case 'LOGIN_LOCKED':
    case 'LOGIN_RATE_LIMITED': return t('signIn.tooMany', { minutes: (res && retryAfterMinutes(res)) ?? 15 })
    case 'PIN_RECOVERY_ON_HOLD': return t('changePin.onHold', { hours: Math.ceil(((res && retryAfterMinutes(res)) ?? 1440) / 60) })
    case 'PIN_UNCHANGED': return t('changePin.unchanged')
    case 'PIN_MISMATCH': return t('signUp.pinMismatch')
    case 'VALIDATION_FAILED': return t('signUp.pinInvalid')
    default: return code && RESTART.has(code) ? t('changePin.expired') : t('signUp.failed')
  }
}

async function call(run: () => Promise<{ data?: unknown; error?: unknown; response: Response }>) {
  try {
    const { data, error, response } = await run()
    return response.ok ? { data } : { code: problemCode(error), error: message(problemCode(error), response) }
  } catch {
    return { error: message(undefined) }
  }
}

const codeSchema = z.object({
  otp: z.string().transform((v) => v.replace(/\s/g, '')).pipe(z.string().regex(/^\d{6}$/, t('signUp.codeInvalid'))),
})
const passwordSchema = z.object({
  password: z.string().min(1, t('signIn.passwordRequired'))
    .refine((p) => new TextEncoder().encode(p).length <= 72, t('signIn.passwordTooLong')),
})

const titles: Record<Exclude<Step, 'done'>, MessageKey> = {
  current: 'changePin.title',
  newPin: 'changePin.newTitle',
  newRepeat: 'signUp.pinRepeatTitle',
  forgotStart: 'changePin.forgotTitle',
  code: 'signUp.codeTitle',
  password: 'changePin.passwordTitle',
  google: 'changePin.googleTitle',
  googleRedeeming: 'changePin.googleTitle',
  recoverPin: 'changePin.newTitle',
  recoverRepeat: 'signUp.pinRepeatTitle',
}

export default function ChangePin() {
  const [params, setSearchParams] = useSearchParams()
  const returnedFlow = params.get('flow') ?? ''
  const returnedCode = params.get('code') ?? ''
  const returnedError = params.get('error') ?? ''

  const [step, setStep] = useState<Step>(() => {
    if (returnedFlow && returnedCode) return 'googleRedeeming'
    if (returnedFlow && returnedError === 'flow_expired') return 'forgotStart'
    if (returnedFlow && returnedError) return 'google'
    return 'current'
  })
  const [flowId, setFlowId] = useState(returnedFlow)
  const [reauth, setReauth] = useState<Reauth>('PASSWORD')
  const [currentPin, setCurrentPin] = useState('')
  const [pin, setPin] = useState('')
  const [error, setError] = useState<string | null>(() =>
    returnedFlow && returnedError ? t(oauthErrors[returnedError] ?? 'oauth.failed') : null)
  const [notSet, setNotSet] = useState(false)
  const [sending, setSending] = useState(false)
  const [googleBusy, setGoogleBusy] = useState(false)
  const [resent, setResent] = useState(false)
  const focusHeading = useCallback((el: HTMLHeadingElement | null) => { el?.focus() }, [])
  const path = { path: { flowId } }

  const mounted = useRef(true)
  useEffect(() => {
    mounted.current = true
    return () => { mounted.current = false }
  }, [])

  useEffect(() => {
    if (!returnedFlow || (!returnedCode && !returnedError)) return
    setSearchParams({}, { replace: true })
    if (!returnedCode) return
    void redeemGoogleOnce(returnedFlow, returnedCode).then((r) => {
      if (!mounted.current) return
      if (!r.error) {
        setError(null)
        setStep('recoverPin')
      } else {
        setError(r.error)
        setStep(r.code && RESTART.has(r.code) ? 'forgotStart' : 'google')
      }
    })
  }, [returnedFlow, returnedCode, returnedError, setSearchParams])

  const sendCode = async () => {
    setError(null)
    setNotSet(false)
    setResent(false)
    setSending(true)
    const r = await call(() => api.POST('/api/v1/change-pin'))
    setSending(false)
    const started = (r.data as { data?: components['schemas']['ChangePinStartResponse'] } | undefined)?.data
    if (r.error || !started?.flowId) {
      setNotSet(r.code === 'PIN_NOT_SET')
      setError(r.error ?? message(undefined))
      return
    }
    setResent(step === 'code')
    setFlowId(started.flowId)
    setReauth(started.reauth ?? 'PASSWORD')
    setStep('code')
  }

  const failRecovery = (r: { code?: string; error: string }) => {
    if (r.code && RESTART.has(r.code)) setStep('forgotStart')
    setError(r.error)
  }

  const startGoogle = async () => {
    setError(null)
    setGoogleBusy(true)
    const r = await call(() => api.POST('/api/v1/change-pin/{flowId}/reauth/google', { params: path }))
    if (r.error) {
      setGoogleBusy(false)
      failRecovery(r)
      return
    }
    window.location.assign('/oauth2/authorization/google')
  }

  if (step === 'done') {
    return (
      <main className="page">
        <h1 ref={focusHeading} tabIndex={-1}>{t('changePin.done')}</h1>
        <Link className="btn btn-primary" to="/settings/profile">{t('changePin.back')}</Link>
      </main>
    )
  }

  const headingNeedsFocus = step === 'forgotStart' || step === 'google'
  const notSetAction = notSet
    ? <Link className="btn btn-secondary btn-sm" to="/pin/setup" state={{ from: '/settings/profile' }}>{t('pinSetup.link')}</Link>
    : undefined

  return (
    <main className="page">
      <h1 key={headingNeedsFocus ? step : 'form'} ref={headingNeedsFocus ? focusHeading : undefined} tabIndex={-1}>
        {t(titles[step])}
      </h1>
      {error && <Alert tone="danger" title={error} action={notSetAction} />}

      {step === 'current' && (
        <>
          <PinStep key="current" label="changePin.currentPin" submit="signUp.continue"
            onSubmit={(p) => { setError(null); setNotSet(false); setCurrentPin(p); setStep('newPin') }} />
          <Button variant="ghost" block onClick={() => { setError(null); setNotSet(false); setStep('forgotStart') }}>
            {t('changePin.forgot')}
          </Button>
        </>
      )}

      {step === 'newPin' && (
        <PinStep key="newPin" label="changePin.newPin" submit="signUp.continue"
          onSubmit={(p) => { setError(null); setPin(p); setStep('newRepeat') }} />
      )}

      {step === 'newRepeat' && (
        <PinStep key="newRepeat" label="signUp.pinRepeat" submit="changePin.submit" onSubmit={async (repeat) => {
          setError(null)
          if (repeat !== pin) { setStep('newPin'); return setError(t('signUp.pinMismatch')) }
          const r = await call(() => api.PUT('/api/v1/change-pin', {
            body: { currentPin, newPin: pin, reEnterNewPin: repeat },
          }))
          if (!r.error) return setStep('done')
          if (r.code === 'INVALID_PIN' || r.code === 'PIN_LOCKED' || r.code === 'PIN_NOT_SET') {
            setNotSet(r.code === 'PIN_NOT_SET')
            setStep('current')
          } else if (r.code === 'PIN_UNCHANGED' || r.code === 'VALIDATION_FAILED' || r.code === 'PIN_MISMATCH') {
            setStep('newPin')
          }
          setError(r.error)
        }} />
      )}

      {step === 'forgotStart' && (
        <div className="auth-form">
          <p className="muted">{t('changePin.forgotIntro')}</p>
          <Button block loading={sending} onClick={() => void sendCode()}>{t('changePin.send')}</Button>
          <Button variant="ghost" block disabled={sending} onClick={() => { setError(null); setNotSet(false); setStep('current') }}>
            {t('changePin.useCurrent')}
          </Button>
        </div>
      )}

      {step === 'code' && (
        <>
          {resent && <Alert tone="success" title={t('changePin.resent')} />}
          <CodeForm key={flowId} sending={sending} onResend={sendCode} onSubmit={async (otp) => {
            setError(null)
            const r = await call(() => api.POST('/api/v1/change-pin/{flowId}/otp', { params: path, body: { otp } }))
            if (r.error) return failRecovery(r)
            setStep(reauth === 'GOOGLE' ? 'google' : 'password')
          }} />
        </>
      )}

      {step === 'password' && (
        <PasswordForm onSubmit={async (password, clearAndFocus) => {
          setError(null)
          const r = await call(() => api.POST('/api/v1/change-pin/{flowId}/reauth', { params: path, body: { password } }))
          if (!r.error) return setStep('recoverPin')
          if (r.code === 'INVALID_PASSWORD') return clearAndFocus(r.error)
          failRecovery(r)
        }} />
      )}

      {step === 'google' && (
        <div className="auth-form">
          <p className="muted">{t('changePin.googleIntro')}</p>
          <Button block loading={googleBusy} onClick={() => void startGoogle()}>{t('signIn.google')}</Button>
        </div>
      )}

      {step === 'googleRedeeming' && (
        <p className="muted" aria-busy="true">{t('oauth.working')}</p>
      )}

      {step === 'recoverPin' && (
        <PinStep key="recoverPin" label="changePin.newPin" submit="signUp.continue"
          onSubmit={(p) => { setError(null); setPin(p); setStep('recoverRepeat') }} />
      )}

      {step === 'recoverRepeat' && (
        <PinStep key="recoverRepeat" label="signUp.pinRepeat" submit="changePin.submit" onSubmit={async (repeat) => {
          setError(null)
          if (repeat !== pin) { setStep('recoverPin'); return setError(t('signUp.pinMismatch')) }
          const r = await call(() => api.POST('/api/v1/change-pin/{flowId}/pin', {
            params: path,
            body: { newPin: pin, reEnterNewPin: repeat },
          }))
          if (!r.error) return setStep('done')
          if (r.code === 'PIN_UNCHANGED' || r.code === 'VALIDATION_FAILED' || r.code === 'PIN_MISMATCH') {
            setStep('recoverPin')
          }
          failRecovery(r)
        }} />
      )}

      <p><Link to="/settings/profile">{t('changePin.back')}</Link></p>
    </main>
  )
}

function CodeForm({ sending, onSubmit, onResend }:
  { sending: boolean; onSubmit: (otp: string) => Promise<void>; onResend: () => Promise<void> }) {
  const { register, handleSubmit, formState: { errors, isSubmitting } } = useForm({ resolver: zodResolver(codeSchema) })
  return (
    <form className="auth-form" noValidate onSubmit={handleSubmit((f) => onSubmit(f.otp))}>
      <p className="muted">{t('changePin.codeSent')}</p>
      <TextField label={t('signUp.code')} inputMode="numeric" autoComplete="one-time-code" autoFocus
        error={errors.otp?.message} {...register('otp')} />
      <Button type="submit" block loading={isSubmitting}>{t('signUp.continue')}</Button>
      <Button variant="ghost" block loading={sending} disabled={isSubmitting} onClick={() => void onResend()}>
        {t('signUp.resend')}
      </Button>
    </form>
  )
}

function PasswordForm({ onSubmit }:
  { onSubmit: (password: string, clearAndFocus: (msg: string) => void) => Promise<void> }) {
  const { register, handleSubmit, setValue, setError, formState: { errors, isSubmitting } } =
    useForm({ resolver: zodResolver(passwordSchema), defaultValues: { password: '' } })
  const clearAndFocus = (msg: string) => {
    setValue('password', '')
    setError('password', { message: msg }, { shouldFocus: true })
  }
  return (
    <form className="auth-form" noValidate onSubmit={handleSubmit((f) => onSubmit(f.password, clearAndFocus))}>
      <TextField label={t('signIn.password')} type="password" autoComplete="current-password" autoFocus
        error={errors.password?.message} {...register('password')} />
      <Button type="submit" block loading={isSubmitting}>{t('signUp.continue')}</Button>
    </form>
  )
}
