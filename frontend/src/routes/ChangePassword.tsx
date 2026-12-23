import { zodResolver } from '@hookform/resolvers/zod'
import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { Link } from 'react-router'
import { z } from 'zod'
import { api, retryAfterMinutes } from '../api/client'
import { t } from '../i18n'
import { Alert, Button, TextField } from '../ui'
import { NewPasswordStep } from './credentialSteps'
import { problemCode } from './money'

function message(code: string | undefined, res?: Response): string {
  switch (code) {
    case 'INVALID_PASSWORD': return t('changePin.passwordWrong')
    case 'PASSWORD_UNCHANGED': return t('password.unchanged')
    case 'PASSWORD_NOT_SET': return t('password.google')
    case 'LOGIN_LOCKED':
    case 'LOGIN_RATE_LIMITED': return t('signIn.tooMany', { minutes: (res && retryAfterMinutes(res)) ?? 15 })
    case 'VALIDATION_FAILED': return t('signUp.passwordRulesUnmet')
    default: return t('signUp.failed')
  }
}

/** Change password (T-155): current → new, sent together (PUT /api/v1/user/password). Other devices are signed out. */
export default function ChangePassword() {
  const [step, setStep] = useState<'current' | 'new' | 'done'>('current')
  const [currentPassword, setCurrentPassword] = useState('')
  const [error, setError] = useState<string | null>(null)

  const save = async (newPassword: string) => {
    setError(null)
    try {
      const { error: problem, response } = await api.PUT('/api/v1/user/password', { body: { currentPassword, newPassword } })
      if (response.ok) { setCurrentPassword(''); setStep('done'); return }
      const code = problemCode(problem)
      if (code !== 'PASSWORD_UNCHANGED' && code !== 'VALIDATION_FAILED' && code) setStep('current')
      setError(message(code, response))
    } catch {
      setError(message(undefined)) // this step stays, so pressing the button again retries
    }
  }

  const back = <Link to="/settings/profile">{t('changePin.back')}</Link>
  if (step === 'done') {
    return (
      <main className="page">
        <h1 ref={(el) => el?.focus()} tabIndex={-1}>{t('password.done')}</h1>
        <p className="muted">{t('password.othersSignedOut')}</p>
        <p>{back}</p>
      </main>
    )
  }
  return (
    <main className="page">
      <h1>{t(step === 'current' ? 'password.changeTitle' : 'password.newTitle')}</h1>
      {error && <Alert tone="danger" title={error} />}
      {step === 'current'
        ? <CurrentForm onSubmit={(p) => { setError(null); setCurrentPassword(p); setStep('new') }} />
        : <NewPasswordStep submit="password.submit" onSubmit={save} />}
      <p>{back}</p>
    </main>
  )
}

const schema = z.object({
  password: z.string().min(1, t('signIn.passwordRequired'))
    .refine((p) => new TextEncoder().encode(p).length <= 72, t('signIn.passwordTooLong')),
})

function CurrentForm({ onSubmit }: { onSubmit: (password: string) => void }) {
  const { register, handleSubmit, formState: { errors } } = useForm({ resolver: zodResolver(schema), defaultValues: { password: '' } })
  return (
    <form className="auth-form" noValidate onSubmit={handleSubmit((f) => onSubmit(f.password))}>
      <TextField label={t('password.current')} type="password" autoComplete="current-password" autoFocus
        error={errors.password?.message} {...register('password')} />
      <Button type="submit" block>{t('signUp.continue')}</Button>
    </form>
  )
}
