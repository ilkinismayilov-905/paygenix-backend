import { useEffect, useId, useState } from 'react'
import { z } from 'zod'
import { api } from '../api/client'
import type { components } from '../api/schema'
import { t } from '../i18n'
import { Alert, Button, Dialog, EmptyState, ErrorState, List, ListRow, Skeleton, TextField } from '../ui'
import { AdminNav } from './AdminNav'
import { problemCode } from './money'

type U = components['schemas']['AdminUserItem']
const MAX_REASON = 500
const emailCheck = z.string().trim().toLowerCase().max(255).pipe(z.email())

const reasonProblem = (reason: string) =>
  !reason ? t('admin.reasonRequired') : reason.length > MAX_REASON ? t('admin.reasonInvalid') : null

/** Why the admin does this; the server keeps it in the audit log. */
function ReasonField({ value, error, hint, onChange }: { value: string; error: string | null; hint: string; onChange: (value: string) => void }) {
  const id = useId()
  return (
    <div className={['field', error && 'field-invalid'].filter(Boolean).join(' ')}>
      <label htmlFor={id} className="field-label">{t('admin.users.emailReason')}</label>
      <div className="field-control field-control-area">
        <textarea id={id} rows={3} maxLength={MAX_REASON} value={value} aria-invalid={error ? true : undefined}
          aria-describedby={`${id}-${error ? 'error' : 'hint'}`} onChange={(e) => onChange(e.target.value)} />
      </div>
      {error ? <p id={`${id}-error`} className="field-error">{error}</p> : <p id={`${id}-hint`} className="field-hint">{hint}</p>}
    </div>
  )
}

/** Admin: find users by email or username, lock/unlock them or change a verified user's email, each with an audit reason. */
export default function AdminUsers() {
  const [query, setQuery] = useState('')
  const [submitted, setSubmitted] = useState('')
  const [items, setItems] = useState<U[] | null | 'failed'>(null)
  const [round, setRound] = useState(0)
  const [target, setTarget] = useState<U | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [lockReason, setLockReason] = useState('')
  const [lockReasonError, setLockReasonError] = useState<string | null>(null)
  const [notice, setNotice] = useState<string | null>(null)

  const [emailTarget, setEmailTarget] = useState<U | null>(null)
  const [newEmail, setNewEmail] = useState('')
  const [reason, setReason] = useState('')
  const [emailFieldError, setEmailFieldError] = useState<string | undefined>()
  const [reasonFieldError, setReasonFieldError] = useState<string | null>(null)
  const [emailError, setEmailError] = useState<string | null>(null)
  const [emailBusy, setEmailBusy] = useState(false)

  useEffect(() => {
    let live = true
    void api.GET('/api/v1/admin/users', { params: { query: { query: submitted, size: 50 } } })
      .then(({ data, response }) => { if (live) setItems(response.ok && Array.isArray(data?.data?.items) ? data.data.items : 'failed') })
      .catch(() => { if (live) setItems('failed') })
    return () => { live = false }
  }, [submitted, round])

  const openEmail = (u: U) => {
    setNotice(null)
    setNewEmail('')
    setReason('')
    setEmailFieldError(undefined)
    setReasonFieldError(null)
    setEmailError(null)
    setEmailTarget(u)
  }

  const toggle = async () => {
    if (!target?.id || busy) return
    const why = lockReason.trim()
    const wrong = reasonProblem(why)
    if (wrong) return setLockReasonError(wrong)
    const lock = target.status !== 'LOCKED'
    setBusy(true); setError(null)
    try {
      const request = { params: { path: { id: target.id } }, body: { reason: why } }
      const { data, error: problem, response } = lock
        ? await api.POST('/api/v1/admin/users/{id}/lock', request)
        : await api.POST('/api/v1/admin/users/{id}/unlock', request)
      if (response.ok && data?.data) {
        const updated = data.data
        setItems((list) => (Array.isArray(list) ? list.map((u) => (u.id === updated.id ? updated : u)) : list))
        setNotice(t(lock ? 'admin.users.locked' : 'admin.users.unlocked', { name: updated.username ?? '' }))
        setTarget(null)
      } else {
        const code = problemCode(problem)
        if (code === 'VALIDATION_FAILED') return setLockReasonError(t('admin.reasonInvalid'))
        setError(t(code === 'CANNOT_LOCK_SELF' ? 'admin.users.self' : code === 'ADMIN_TARGET' ? 'admin.users.admin' : 'admin.decideFailed'))
      }
    } catch {
      setError(t('admin.decideFailed'))
    } finally {
      setBusy(false)
    }
  }

  const saveEmail = async () => {
    if (!emailTarget?.id || emailBusy) return
    setEmailFieldError(undefined)
    setReasonFieldError(null)
    setEmailError(null)
    const parsedEmail = emailCheck.safeParse(newEmail)
    const trimmedReason = reason.trim()
    let bad = false
    if (!parsedEmail.success) {
      setEmailFieldError(t('signIn.emailInvalid'))
      bad = true
    } else if (parsedEmail.data === (emailTarget.email ?? '').toLowerCase()) {
      setEmailFieldError(t('admin.users.emailUnchanged'))
      bad = true
    }
    const wrongReason = reasonProblem(trimmedReason)
    if (wrongReason) {
      setReasonFieldError(wrongReason)
      bad = true
    }
    if (bad || !parsedEmail.success) return

    setEmailBusy(true)
    try {
      const { data, error: problem, response } = await api.POST('/api/v1/admin/users/{id}/email', {
        params: { path: { id: emailTarget.id } },
        body: { email: parsedEmail.data, reason: trimmedReason },
      })
      if (response.ok && data?.data) {
        const updated = data.data
        setItems((list) => (Array.isArray(list) ? list.map((u) => (u.id === updated.id ? updated : u)) : list))
        setNotice(t('admin.users.emailChanged', { name: updated.username ?? '', email: updated.email ?? parsedEmail.data }))
        setEmailTarget(null)
        return
      }
      switch (problemCode(problem)) {
        case 'EMAIL_TAKEN': setEmailFieldError(t('changeEmail.taken')); return
        case 'EMAIL_UNCHANGED': setEmailFieldError(t('admin.users.emailUnchanged')); return
        case 'KYC_REQUIRED': setEmailError(t('admin.users.kycRequired')); return
        case 'CANNOT_EDIT_SELF': setEmailError(t('admin.users.emailSelf')); return
        case 'ADMIN_TARGET': setEmailError(t('admin.users.emailAdmin')); return
        case 'VALIDATION_FAILED': setEmailError(t('signUp.invalid')); return
        default: setEmailError(t('admin.decideFailed'))
      }
    } catch {
      setEmailError(t('admin.decideFailed'))
    } finally {
      setEmailBusy(false)
    }
  }

  return (
    <main className="page">
      <h1>{t('admin.nav.users')}</h1>
      <AdminNav />
      <form className="cards-issue auth-form" role="search" onSubmit={(e) => { e.preventDefault(); setItems(null); setSubmitted(query.trim()); setRound((r) => r + 1) }}>
        <TextField label={t('admin.users.search')} type="search" value={query} onChange={(e) => setQuery(e.target.value)} maxLength={100} />
        <Button type="submit">{t('admin.users.find')}</Button>
      </form>
      {notice && <div ref={(el) => el?.focus()} tabIndex={-1}><Alert tone="success" title={notice} /></div>}
      {items === null ? <div aria-busy="true"><Skeleton height="12rem" /></div>
        : items === 'failed' ? <ErrorState title={t('admin.users.failed')}
            action={<Button variant="secondary" onClick={() => { setItems(null); setRound((r) => r + 1) }}>{t('error.retry')}</Button>} />
        : items.length === 0 ? <EmptyState title={t('admin.users.none')} />
        : (
          <List label={t('admin.nav.users')}>
            {items.map((u) => (
              <ListRow key={u.id}
                title={<>{u.fullName || u.username}{u.status === 'LOCKED' && <> · <strong>{t('admin.users.lockedBadge')}</strong></>}</>}
                subtitle={`@${u.username ?? ''} · ${u.email ?? ''}${u.verified ? ` · ${t('admin.users.verified')}` : ''}${u.roles?.includes('ADMIN_ROLE') ? ` · ${t('admin.users.adminBadge')}` : ''}`}
                trailing={u.roles?.includes('ADMIN_ROLE') ? undefined : (
                  <div className="transfer-actions">
                    <Button size="sm" variant="secondary"
                      aria-label={t('admin.users.emailOne', { name: u.username ?? '' })}
                      onClick={() => openEmail(u)}>
                      {t('admin.users.email')}
                    </Button>
                    <Button size="sm" variant={u.status === 'LOCKED' ? 'secondary' : 'danger'}
                      aria-label={t(u.status === 'LOCKED' ? 'admin.users.unlockOne' : 'admin.users.lockOne', { name: u.username ?? '' })}
                      onClick={() => { setError(null); setNotice(null); setLockReason(''); setLockReasonError(null); setTarget(u) }}>
                      {t(u.status === 'LOCKED' ? 'admin.users.unlock' : 'admin.users.lock')}
                    </Button>
                  </div>
                )} />
            ))}
          </List>
        )}
      <Dialog open={target !== null} onClose={() => setTarget(null)} dismissable={!busy}
        title={t(target?.status === 'LOCKED' ? 'admin.users.unlockTitle' : 'admin.users.lockTitle', { name: target?.username ?? '' })}
        actions={<>
          <Button variant="secondary" disabled={busy} onClick={() => setTarget(null)}>{t('sessions.keep')}</Button>
          <Button variant={target?.status === 'LOCKED' ? 'primary' : 'danger'} loading={busy} onClick={() => void toggle()}>
            {t(target?.status === 'LOCKED' ? 'admin.users.unlock' : 'admin.users.lock')}
          </Button>
        </>}>
        {error && <Alert tone="danger" title={error} />}
        <p>{t(target?.status === 'LOCKED' ? 'admin.users.unlockBody' : 'admin.users.lockBody')}</p>
        <ReasonField value={lockReason} error={lockReasonError} hint={t('admin.users.lockReasonHint')}
          onChange={(value) => { setLockReason(value); setLockReasonError(null) }} />
      </Dialog>
      <Dialog open={emailTarget !== null} onClose={() => setEmailTarget(null)} dismissable={!emailBusy}
        title={t('admin.users.emailTitle', { name: emailTarget?.username ?? '' })}
        actions={<>
          <Button variant="secondary" disabled={emailBusy} onClick={() => setEmailTarget(null)}>{t('sessions.keep')}</Button>
          <Button type="submit" form="admin-email-form" loading={emailBusy}>{t('admin.users.emailSubmit')}</Button>
        </>}>
        <form id="admin-email-form" className="auth-form" onSubmit={(e) => { e.preventDefault(); void saveEmail() }} noValidate>
          {emailError && <Alert tone="danger" title={emailError} />}
          {emailTarget && !emailTarget.verified && !emailError && <Alert tone="warning" title={t('admin.users.kycRequired')} />}
          <p>{t('admin.users.emailBody')}</p>
          <p className="muted">{t('admin.users.emailCurrent', { email: emailTarget?.email ?? '' })}</p>
          <TextField label={t('admin.users.emailNew')} type="email" autoComplete="off" maxLength={255}
            value={newEmail} error={emailFieldError}
            onChange={(e) => { setNewEmail(e.target.value); setEmailFieldError(undefined) }} />
          <ReasonField value={reason} error={reasonFieldError} hint={t('admin.users.emailReasonHint')}
            onChange={(value) => { setReason(value); setReasonFieldError(null) }} />
        </form>
      </Dialog>
    </main>
  )
}
