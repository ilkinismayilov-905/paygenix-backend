import { fireEvent, render, screen } from '@testing-library/react'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { signedIn, signedOut } from '../auth/session'
import { routes } from '../router'

const json = (status: number, body: unknown, headers: Record<string, string> = {}) =>
  new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json', ...headers } })
const ok = (data: unknown) => json(200, { data })

let start: () => Response
let confirm: () => Response
let change: () => Response
let startPin: () => Response
const calls: { path: string; body: unknown }[] = []

beforeEach(() => {
  calls.length = 0
  start = () => ok('flow-1')
  confirm = () => ok(null)
  change = () => ok(null)
  startPin = () => json(403, { code: 'PIN_RECOVERY_ON_HOLD' }, { 'Retry-After': '80000' })
  vi.stubGlobal('fetch', async (req: Request) => {
    const path = new URL(req.url).pathname
    if (path === '/api/v1/auth/me') return ok({ id: 1, username: 'nigar', pendingLegalDocuments: [] })
    if (path === '/api/v1/change-pin') return startPin()
    if (path.includes('password')) {
      calls.push({ path, body: await req.clone().json() })
      if (path === '/api/v1/user/password') return change()
      return path.endsWith('/password-reset') ? start() : confirm()
    }
    return json(404, {})
  })
})
afterEach(() => { vi.unstubAllGlobals(); signedOut() })

const open = (entry: string) => render(<RouterProvider router={createMemoryRouter(routes, { initialEntries: [entry] })} />)
const type = async (label: string, value: string) =>
  fireEvent.change(await screen.findByLabelText(label), { target: { value } })
const click = (name: string) => fireEvent.click(screen.getByRole('button', { name }))

async function toNewPassword(alreadyOpen = false) {
  signedOut()
  if (!alreadyOpen) open('/reset-password')
  await type('Email', 'nigar@example.com')
  click('Email me a code')
  await type('Code', '123 456')
  click('Continue')
  await screen.findByRole('heading', { name: 'Choose a new password' })
}

test('sign-in leads to the reset; email, code and new password end at sign-in with a notice', async () => {
  signedOut()
  open('/sign-in')
  fireEvent.click(await screen.findByRole('link', { name: 'Forgot password?' }))
  await screen.findByRole('heading', { name: 'Reset your password' })
  await toNewPassword(true)
  await type('Password', 'another-long-password')
  click('Change password')
  expect(await screen.findByText('Your password is changed. Sign in with the new one.')).toBeInTheDocument()
  expect(calls).toEqual([
    { path: '/api/v1/auth/password-reset', body: { email: 'nigar@example.com' } },
    { path: '/api/v1/auth/password-reset/flow-1', body: { otp: '123456', newPassword: 'another-long-password' } },
  ])
})

test('a wrong code goes back to the code step; an expired one starts over', async () => {
  confirm = () => json(400, { code: 'INVALID_OTP' })
  await toNewPassword()
  await type('Password', 'another-long-password')
  click('Change password')
  expect(await screen.findByLabelText('Code')).toBeInTheDocument()
  expect(screen.getByRole('alert')).toHaveTextContent('That code is not right')

  confirm = () => json(429, { code: 'TOO_MANY_ATTEMPTS' })
  await type('Code', '654321')
  click('Continue')
  await type('Password', 'another-long-password')
  click('Change password')
  expect(await screen.findByLabelText('Email')).toBeInTheDocument()
  expect(screen.getByRole('alert')).toHaveTextContent('Too many wrong codes')
})

test('the daily reset limit shows the Retry-After hours', async () => {
  signedOut()
  start = () => json(429, { code: 'PASSWORD_RESET_LIMIT' }, { 'Retry-After': '5400' })
  open('/reset-password')
  await type('Email', 'nigar@example.com')
  click('Email me a code')
  expect(await screen.findByRole('alert')).toHaveTextContent('Try again in 2 h.')
})

test('changing the password: a wrong current one can be corrected, then it is done', async () => {
  signedIn('session')
  change = () => json(403, { code: 'INVALID_PASSWORD' })
  open('/settings/password')
  await type('Current password', 'wrong-password')
  click('Continue')
  await type('Password', 'another-long-password')
  click('Change password')
  expect(await screen.findByText('Wrong password. Try again.')).toBeInTheDocument()

  change = () => ok(null)
  await type('Current password', 'correct-horse-battery')
  click('Continue')
  await type('Password', 'another-long-password')
  click('Change password')
  expect(await screen.findByRole('heading', { name: 'Your password is changed.' })).toHaveFocus()
  expect(calls.at(-1)).toEqual({
    path: '/api/v1/user/password', body: { currentPassword: 'correct-horse-battery', newPassword: 'another-long-password' },
  })
})

test('PIN recovery on hold after a reset says how long', async () => {
  signedIn('session')
  open('/settings/pin')
  fireEvent.click(await screen.findByRole('button', { name: 'Forgot PIN?' }))
  click('Email me a code')
  expect(await screen.findByRole('alert')).toHaveTextContent('Try again in 23 h.')
})
