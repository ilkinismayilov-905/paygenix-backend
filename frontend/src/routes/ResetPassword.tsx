import { zodResolver } from '@hookform/resolvers/zod'
import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { Link, useNavigate } from 'react-router'
import { z } from 'zod'
import { api, retryAfterMinutes } from '../api/client'
import { t, type MessageKey } from '../i18n'
import { Alert, Button, TextField } from '../ui'
import { CodeStep, NewPasswordStep } from './credentialSteps'
import { Logo } from './Logo'
import { problemCode } from './money'

/**
 * Forgot password (T-155): email → code → new password. The code and the password go to the server together,
 * so a wrong code is only known after the last step and leads back to the code.
 */
type Step = 'email' | 'code' | 'password'

const titles: Record<Step, MessageKey> = { email: 'password.resetTitle', code: 'signUp.codeTitle', password: 'password.newTitle' }

function message(code: string | undefined, res?: Response): string {
  switch (code) {
    case 'OTP_SEND_TOO_FREQUENT': return t('signUp.sendTooFrequent')
    case 'PASSWORD_RESET_LIMIT':
      return t('signUp.mailLimit', { hours: Math.max(1, Math.ceil(((res && retryAfterMinutes(res)) ?? 60) / 60)) })
    case 'INVALID_OTP': return t('signUp.codeWrong')
    case 'OTP_EXPIRED': return t('signUp.codeExpired')
    case 'TOO_MANY_ATTEMPTS': return t('signUp.tooManyCodes')
    case 'VALIDATION_FAILED': return t('signUp.invalid')
    default: return t('signUp.failed')
  }
}

export default function ResetPassword() {
  const [step, setStep] = useState<Step>('email')
  const [email, setEmail] = useState('')
  const [flowId, setFlowId] = useState('')
  const [otp, setOtp] = useState('')
  const [error, setError] = useState<string | null>(null)
  const [resent, setResent] = useState(false)
  const navigate = useNavigate()
  const go = (next: Step) => { setError(null); setResent(false); setStep(next) }

  const sendCode = async (to: string) => {
    setError(null)
    setResent(false)
    try {
      const { data, error: problem, response } = await api.POST('/api/v1/auth/password-reset', { body: { email: to } })
      if (!data?.data) return setError(message(problemCode(problem), response))
      setEmail(to)
      setFlowId(data.data)
      setResent(step === 'code')
      setStep('code')
    } catch {
      setError(message(undefined))
    }
  }

  const save = async (newPassword: string) => {
    setError(null)
    try {
      const { error: problem, response } = await api.POST('/api/v1/auth/password-reset/{flowId}', {
        params: { path: { flowId } }, body: { otp, newPassword },
      })
      if (response.ok) return void navigate('/sign-in', { replace: true, state: { passwordChanged: true } })
      const code = problemCode(problem)
      if (code === 'INVALID_OTP') go('code')
      if (code === 'OTP_EXPIRED' || code === 'TOO_MANY_ATTEMPTS') go('email')
      setError(message(code, response))
    } catch {
      setError(message(undefined)) // this step stays, so pressing the button again retries
    }
  }

  return (
    <main className="auth">
      <div className="auth-panel">
        <Logo size={40} />
        <h1>{t(titles[step])}</h1>
        {error && <Alert tone="danger" title={error} />}
        {resent && <Alert tone="success" title={t('signUp.resent')} />}
        {step === 'email' && <EmailForm email={email} onSubmit={sendCode} />}
        {step === 'code' && (
          // the server answers the same for every email, so the page cannot tell whether there is an account
          <CodeStep key={flowId} intro={t('password.codeSent', { email })} onBack={() => go('email')}
            onResend={() => sendCode(email)} onSubmit={async (code) => { setOtp(code); go('password') }} />
        )}
        {step === 'password' && <NewPasswordStep submit="password.submit" onSubmit={save} />}
        <p className="muted"><Link to="/sign-in">{t('password.backToSignIn')}</Link></p>
      </div>
    </main>
  )
}

const emailSchema = z.object({ email: z.string().trim().max(255).pipe(z.email({ error: t('signIn.emailInvalid') })) })

function EmailForm({ email, onSubmit }: { email: string; onSubmit: (email: string) => Promise<void> }) {
  const { register, handleSubmit, formState: { errors, isSubmitting } } =
    useForm({ resolver: zodResolver(emailSchema), defaultValues: { email } })
  return (
    <form className="auth-form" noValidate onSubmit={handleSubmit((f) => onSubmit(f.email))}>
      <p className="muted">{t('password.resetIntro')}</p>
      <TextField label={t('signIn.email')} type="email" autoComplete="email" autoFocus error={errors.email?.message} {...register('email')} />
      <Button type="submit" block loading={isSubmitting}>{t('changePin.send')}</Button>
    </form>
  )
}
