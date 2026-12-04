import { fireEvent, render, screen } from '@testing-library/react'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { signedIn, signedOut } from '../auth/session'
import { routes } from '../router'

const json = (status: number, body: unknown, headers: Record<string, string> = {}) =>
  new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json', ...headers } })
const ok = (data: unknown) => json(200, { data })

let direct: () => Response
let start: () => Response
let otp: () => Response
let reauth: () => Response | Promise<Response>
let reauthGoogle: () => Response
let pin: () => Response
const calls: { method: string; path: string; body: unknown }[] = []
const assign = vi.fn()

beforeEach(() => {
  calls.length = 0
  assign.mockReset()
  signedIn('session')
  direct = () => ok(null)
  start = () => ok({ flowId: 'flow-1', reauth: 'PASSWORD' })
  otp = () => ok(null)
  reauth = () => ok(null)
  reauthGoogle = () => ok(null)
  pin = () => ok(null)
  vi.stubGlobal('location', { ...window.location, origin: window.location.origin, assign })
  vi.stubGlobal('fetch', async (req: Request) => {
    const url = new URL(req.url)
    if (url.pathname === '/api/v1/auth/me') return ok({ id: 1, username: 'nigar', pendingLegalDocuments: [] })
    if (url.pathname.startsWith('/api/v1/change-pin')) {
      calls.push({ method: req.method, path: url.pathname, body: req.body ? await req.clone().json() : null })
      if (url.pathname === '/api/v1/change-pin' && req.method === 'PUT') return direct()
      if (url.pathname === '/api/v1/change-pin' && req.method === 'POST') return start()
      if (url.pathname.endsWith('/otp')) return otp()
      if (url.pathname.endsWith('/reauth/google')) return reauthGoogle()
      if (url.pathname.endsWith('/reauth')) return reauth()
      return pin()
    }
    return json(404, {})
  })
})
afterEach(() => { vi.unstubAllGlobals(); signedOut() })

const open = (entry = '/settings/pin') =>
  render(<RouterProvider router={createMemoryRouter(routes, { initialEntries: [entry] })} />)
const click = (name: string) => fireEvent.click(screen.getByRole('button', { name }))
async function enterPin(value: string, button: string) {
  fireEvent.paste(await screen.findByLabelText('Digit 1 of 6'), { clipboardData: { getData: () => value } })
  click(button)
}
async function toForgotCode() {
  open()
  fireEvent.click(await screen.findByRole('button', { name: 'Forgot PIN?' }))
  fireEvent.click(await screen.findByRole('button', { name: 'Email me a code' }))
  fireEvent.change(await screen.findByLabelText('Code'), { target: { value: '123 456' } })
  click('Continue')
}

test('current PIN, new PIN and repeat change the PIN directly', async () => {
  open()
  await enterPin('123456', 'Continue')
  expect(await screen.findByRole('heading', { name: 'Choose a new PIN' })).toBeInTheDocument()
  await enterPin('246810', 'Continue')
  await screen.findByRole('heading', { name: 'Repeat your PIN' })
  await enterPin('246810', 'Change PIN')
  expect(await screen.findByRole('heading', { name: 'Your PIN is changed.' })).toHaveFocus()
  expect(calls).toEqual([
    { method: 'PUT', path: '/api/v1/change-pin', body: { currentPin: '123456', newPin: '246810', reEnterNewPin: '246810' } },
  ])
})

test('wrong current PIN returns to current PIN step; PIN_NOT_SET offers PIN setup', async () => {
  direct = () => json(403, { code: 'INVALID_PIN' })
  open()
  await enterPin('000000', 'Continue')
  await screen.findByRole('heading', { name: 'Choose a new PIN' })
  await enterPin('246810', 'Continue')
  await screen.findByRole('heading', { name: 'Repeat your PIN' })
  await enterPin('246810', 'Change PIN')
  expect(await screen.findByText('Wrong PIN. Try again.')).toBeInTheDocument()
  expect(screen.getByRole('heading', { name: 'Change your PIN' })).toBeInTheDocument()

  direct = () => json(403, { code: 'PIN_NOT_SET' })
  await enterPin('000000', 'Continue')
  await screen.findByRole('heading', { name: 'Choose a new PIN' })
  await enterPin('246810', 'Continue')
  await screen.findByRole('heading', { name: 'Repeat your PIN' })
  await enterPin('246810', 'Change PIN')
  expect(await screen.findByText('You have not set a PIN yet.')).toBeInTheDocument()
  expect(screen.getByRole('link', { name: 'Set PIN' })).toHaveAttribute('href', '/pin/setup')
})

test('forgot PIN: email code + password + new PIN and repeat recover the PIN', async () => {
  await toForgotCode()
  expect(await screen.findByRole('heading', { name: 'Confirm your password' })).toBeInTheDocument()
  reauth = () => json(403, { code: 'INVALID_PASSWORD' })
  fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'wrong-pass' } })
  click('Continue')
  expect(await screen.findByText('Wrong password. Try again.')).toBeInTheDocument()
  expect(screen.getByLabelText('Password')).toHaveFocus()

  reauth = () => ok(null)
  fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'correct-horse-battery' } })
  click('Continue')
  expect(await screen.findByRole('heading', { name: 'Choose a new PIN' })).toBeInTheDocument()
  await enterPin('246810', 'Continue')
  await screen.findByRole('heading', { name: 'Repeat your PIN' })
  await enterPin('246810', 'Change PIN')
  expect(await screen.findByRole('heading', { name: 'Your PIN is changed.' })).toHaveFocus()
  expect(calls).toEqual([
    { method: 'POST', path: '/api/v1/change-pin', body: null },
    { method: 'POST', path: '/api/v1/change-pin/flow-1/otp', body: { otp: '123456' } },
    { method: 'POST', path: '/api/v1/change-pin/flow-1/reauth', body: { password: 'wrong-pass' } },
    { method: 'POST', path: '/api/v1/change-pin/flow-1/reauth', body: { password: 'correct-horse-battery' } },
    { method: 'POST', path: '/api/v1/change-pin/flow-1/pin', body: { newPin: '246810', reEnterNewPin: '246810' } },
  ])
})

test('forgot PIN for Google account prepares cookie redirect and redeems returned code', async () => {
  start = () => ok({ flowId: 'flow-g', reauth: 'GOOGLE' })
  await toForgotCode()
  expect(await screen.findByRole('heading', { name: 'Confirm with Google' })).toHaveFocus()
  click('Continue with Google')
  await vi.waitFor(() => expect(assign).toHaveBeenCalledWith('/oauth2/authorization/google'))
  expect(calls.at(-1)).toEqual({ method: 'POST', path: '/api/v1/change-pin/flow-g/reauth/google', body: null })
})

test('returning from Google with flow and code redeems proof after search-param cleanup', async () => {
  reauth = async () => {
    await new Promise((r) => setTimeout(r, 20))
    return ok(null)
  }
  open('/settings/pin?flow=flow-ret&code=one-time-google-code')
  expect(await screen.findByRole('heading', { name: 'Choose a new PIN' })).toBeInTheDocument()
  await enterPin('135790', 'Continue')
  await screen.findByRole('heading', { name: 'Repeat your PIN' })
  await enterPin('135790', 'Change PIN')
  expect(await screen.findByRole('heading', { name: 'Your PIN is changed.' })).toHaveFocus()
  expect(calls).toEqual([
    { method: 'POST', path: '/api/v1/change-pin/flow-ret/reauth', body: { oauthCode: 'one-time-google-code' } },
    { method: 'POST', path: '/api/v1/change-pin/flow-ret/pin', body: { newPin: '135790', reEnterNewPin: '135790' } },
  ])
})

test('returning from Google with wrong_google_account or flow_expired shows the right step', async () => {
  const first = open('/settings/pin?flow=flow-wrong&error=wrong_google_account')
  expect(await screen.findByText('Sign in with the Google account of this Paygenix profile.')).toBeInTheDocument()
  expect(screen.getByRole('button', { name: 'Continue with Google' })).toBeInTheDocument()
  first.unmount()

  open('/settings/pin?flow=flow-old&error=flow_expired')
  expect(await screen.findByText(/has expired/)).toBeInTheDocument()
  expect(screen.getByRole('heading', { name: 'Recover your PIN' })).toHaveFocus()
})

test.each([
  [410, 'FLOW_EXPIRED', /has expired/],
  [404, 'NOT_FOUND', /has expired/],
  [409, 'INVALID_STEP', /has expired/],
  [429, 'TOO_MANY_ATTEMPTS', /Request a new code/],
])('%i %s goes back to forgot-PIN start', async (status, code, text) => {
  otp = () => json(status, { code })
  await toForgotCode()
  expect(await screen.findByText(text)).toBeInTheDocument()
  expect(screen.getByRole('heading', { name: 'Recover your PIN' })).toHaveFocus()
  expect(screen.getByRole('button', { name: 'Email me a code' })).toBeInTheDocument()
})

test('a new code starts a new flow and says so; offline keeps the step', async () => {
  let n = 0
  start = () => ok({ flowId: `flow-${++n}`, reauth: 'PASSWORD' })
  otp = () => { throw new TypeError('offline') }
  await toForgotCode()
  expect(await screen.findByText(/Check your connection/)).toBeInTheDocument()
  click('Send a new code')
  expect(await screen.findByText('A new code is on its way.')).toBeInTheDocument()
  expect(screen.getByLabelText('Code')).toHaveValue('')
  otp = () => ok(null)
  fireEvent.change(screen.getByLabelText('Code'), { target: { value: '654321' } })
  click('Continue')
  await screen.findByRole('heading', { name: 'Confirm your password' })
  expect(calls.at(-1)).toEqual({ method: 'POST', path: '/api/v1/change-pin/flow-2/otp', body: { otp: '654321' } })
})

test('a code asked for too soon shows the wait', async () => {
  start = () => json(429, { code: 'OTP_SEND_TOO_FREQUENT' }, { 'Retry-After': '60' })
  open()
  fireEvent.click(await screen.findByRole('button', { name: 'Forgot PIN?' }))
  fireEvent.click(await screen.findByRole('button', { name: 'Email me a code' }))
  expect(await screen.findByText('A code was sent a moment ago. Try again in 1 min.')).toBeInTheDocument()
})

test('the same PIN as before asks for another; a mismatch sends nothing', async () => {
  direct = () => json(400, { code: 'PIN_UNCHANGED' })
  open()
  await enterPin('123456', 'Continue')
  await screen.findByRole('heading', { name: 'Choose a new PIN' })
  await enterPin('246810', 'Continue')
  await screen.findByRole('heading', { name: 'Repeat your PIN' })
  await enterPin('246811', 'Change PIN')
  expect(await screen.findByText(/did not match/)).toBeInTheDocument()
  expect(calls).toHaveLength(0)
  await enterPin('123456', 'Continue')
  await screen.findByRole('heading', { name: 'Repeat your PIN' })
  await enterPin('123456', 'Change PIN')
  expect(await screen.findByText('The new PIN must differ from the current one.')).toBeInTheDocument()
  expect(screen.getByRole('heading', { name: 'Choose a new PIN' })).toBeInTheDocument()
})
