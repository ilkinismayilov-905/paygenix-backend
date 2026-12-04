import { useCallback, useState } from 'react'
import { Link, useSearchParams } from 'react-router'
import { api } from '../api/client'
import { broadcastSignOut, signedOut } from '../auth/session'
import { t } from '../i18n'
import { Alert, Button } from '../ui'
import { problemCode } from './money'

/**
 * Target of the one-time sign-out-everywhere link in the PIN-changed security email (T-139).
 * Uses an explicit button + POST so mail link scanners cannot trigger it by prefetching the URL.
 */
export default function RevokeSessions() {
  const [params] = useSearchParams()
  const token = params.get('token') ?? ''
  const [state, setState] = useState<'ready' | 'done' | 'invalid'>(token ? 'ready' : 'invalid')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const focusHeading = useCallback((el: HTMLHeadingElement | null) => { el?.focus() }, [])

  const confirm = async () => {
    setBusy(true)
    setError(null)
    try {
      const { error: problem, response } = await api.POST('/api/v1/auth/sessions/revoke-by-token', { body: { token } })
      if (response.ok) {
        signedOut()
        broadcastSignOut()
        setState('done')
        return
      }
      const code = problemCode(problem)
      if (code === 'INVALID_SIGN_OUT_TOKEN' || code === 'VALIDATION_FAILED') {
        setState('invalid')
        return
      }
      setError(t('sessions.allFailed'))
    } catch {
      setError(t('sessions.allFailed'))
    } finally {
      setBusy(false)
    }
  }

  if (state === 'done') {
    return (
      <main className="auth">
        <div className="auth-panel">
          <h1 ref={focusHeading} tabIndex={-1}>{t('revokeLink.done')}</h1>
          <p className="muted">{t('revokeLink.doneBody')}</p>
          <Link className="btn btn-primary btn-block" to="/sign-in">{t('changeEmail.signIn')}</Link>
        </div>
      </main>
    )
  }

  if (state === 'invalid') {
    return (
      <main className="auth">
        <div className="auth-panel">
          <h1 ref={focusHeading} tabIndex={-1}>{t('revokeLink.title')}</h1>
          <Alert tone="danger" title={t('revokeLink.invalid')} />
          <Link className="btn btn-secondary btn-block" to="/settings/sessions">{t('sessions.link')}</Link>
        </div>
      </main>
    )
  }

  return (
    <main className="auth">
      <div className="auth-panel">
        <h1>{t('revokeLink.title')}</h1>
        {error && <Alert tone="danger" title={error} />}
        <p className="muted">{t('revokeLink.body')}</p>
        <Button variant="danger" block loading={busy} onClick={() => void confirm()}>
          {t('sessions.allConfirm')}
        </Button>
      </div>
    </main>
  )
}
