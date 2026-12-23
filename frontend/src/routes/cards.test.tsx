import { fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { signedIn, signedOut } from '../auth/session'
import { routes } from '../router'

const json = (status: number, body: unknown) =>
  new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } })
const ok = (data: unknown) => json(200, { data })
const card = (id: number, last4: string, amount = '0.00', currency = 'AZN') =>
  ({ id, maskedNumber: `**** **** **** ${last4}`, expirationDate: '2029-11', cardHolderName: 'NIGAR ALIYEVA', cardNetwork: 'VISA', currency, amount })

let mine: ReturnType<typeof card>[]
let issue: (body: { currency: string }) => Response
let one: (id: string) => Response
let close: () => Response
const activityAsked: (string | null)[] = []
const issueKeys: (string | null)[] = []
beforeEach(() => {
  activityAsked.length = 0
  issueKeys.length = 0
  signedIn('session')
  mine = [card(7, '2207', '89.80')]
  issue = ({ currency }) => { const c = card(8, '8778', '0.00', currency); mine = [...mine, c]; return json(201, { data: { cardNumber: '4000001984948778', card: c } }) }
  one = (id) => { const c = mine.find((m) => String(m.id) === id); return c ? ok(c) : json(404, { code: 'NOT_FOUND' }) }
  close = () => ok(null)
  vi.stubGlobal('fetch', async (req: Request) => {
    const url = new URL(req.url)
    if (url.pathname === '/api/v1/auth/me') return ok({ id: 1, username: 'nigar', pendingLegalDocuments: [] })
    if (url.pathname === '/api/v1/cards/me') return ok(mine)
    if (url.pathname === '/api/v1/cards' && req.method === 'POST') issueKeys.push(req.headers.get('Idempotency-Key'))
    if (url.pathname === '/api/v1/cards' && req.method === 'POST') return issue(await req.clone().json())
    if (url.pathname === '/api/v1/cards/me/activity') {
      activityAsked.push(url.searchParams.get('cardId'))
      return ok({ items: [{ id: 1, cardId: 7, last4: '2207', kind: 'TOP_UP', amount: '89.80', currency: 'AZN', createdAt: '2026-11-05T09:23:54Z' }], page: 0, size: 20, hasNext: false })
    }
    const m = /^\/api\/v1\/cards\/(\w+)$/.exec(url.pathname)
    if (m && req.method === 'GET') return one(m[1]!)
    if (m && req.method === 'DELETE') return close()
    return json(404, {})
  })
})
afterEach(() => { vi.unstubAllGlobals(); signedOut() })

const open = (path: string) => {
  const router = createMemoryRouter(routes, { initialEntries: [path] })
  render(<RouterProvider router={router} />)
  return router
}

test('a retry after a lost answer reuses the key and gets the same card without its number', async () => {
  const first = issue
  issue = (body) => { first(body); throw new TypeError('network') } // issued, but the answer is lost
  open('/cards')
  await screen.findByRole('list', { name: 'Your cards' })
  fireEvent.click(screen.getByRole('button', { name: 'Issue a card' }))
  expect(await screen.findByRole('alert')).toHaveTextContent('The card was not issued')
  issue = () => json(201, { data: { card: mine[1] } })
  fireEvent.click(screen.getByRole('button', { name: 'Issue a card' }))
  expect(await screen.findByText(/issued on the earlier try/)).toBeInTheDocument()
  expect(screen.queryByRole('dialog')).toBeNull()
  expect(issueKeys).toHaveLength(2)
  expect(issueKeys[0]).toBeTruthy()
  expect(issueKeys[1]).toBe(issueKeys[0])
  issue = first
  fireEvent.click(screen.getByRole('button', { name: 'Issue a card' }))
  await screen.findByRole('dialog', { name: 'Your new card' })
  expect(issueKeys[2]).not.toBe(issueKeys[0]) // after a success the next click is a new card
})

test('a lost AZN answer keeps its key while USD is tried in between', async () => {
  const first = issue
  issue = (body) => { first(body); throw new TypeError('network') }
  open('/cards')
  await screen.findByRole('list', { name: 'Your cards' })
  fireEvent.click(screen.getByRole('button', { name: 'Issue a card' })) // AZN, answer lost
  expect(await screen.findByRole('alert')).toHaveTextContent('The card was not issued')
  fireEvent.change(screen.getByLabelText('Currency'), { target: { value: 'USD' } })
  fireEvent.click(screen.getByRole('button', { name: 'Issue a card' })) // USD, answer lost too
  await waitFor(() => expect(issueKeys).toHaveLength(2))
  fireEvent.change(screen.getByLabelText('Currency'), { target: { value: 'AZN' } })
  issue = () => json(201, { data: { card: mine[1] } })
  fireEvent.click(screen.getByRole('button', { name: 'Issue a card' })) // the AZN retry
  expect(await screen.findByText(/issued on the earlier try/)).toBeInTheDocument()
  expect(issueKeys[1]).not.toBe(issueKeys[0])
  expect(issueKeys[2]).toBe(issueKeys[0])
})

test('issuing a card shows its full number once and adds it to the list', async () => {
  open('/cards')
  const list = await screen.findByRole('list', { name: 'Your cards' })
  expect(within(list).getAllByRole('link')).toHaveLength(1)
  fireEvent.change(screen.getByLabelText('Currency'), { target: { value: 'USD' } })
  fireEvent.click(screen.getByRole('button', { name: 'Issue a card' }))
  const dialog = await screen.findByRole('dialog', { name: 'Your new card' })
  expect(within(dialog).getByText('4000 0019 8494 8778')).toBeInTheDocument()
  fireEvent.click(within(dialog).getByRole('button', { name: 'Done' }))
  expect(screen.queryByText('4000 0019 8494 8778')).toBeNull()
  expect(await within(list).findByText('$0.00')).toBeInTheDocument()
})

test('a failed issue says so', async () => {
  issue = () => json(500, {})
  open('/cards')
  fireEvent.click(await screen.findByRole('button', { name: 'Issue a card' }))
  expect(await screen.findByText(/The card was not issued/)).toBeInTheDocument()
})

test('the detail shows the card and only its activity', async () => {
  open('/cards/7')
  expect(await screen.findByRole('heading', { name: 'Card ending in 2207' })).toBeInTheDocument()
  expect(await screen.findByText('+₼89.80')).toBeInTheDocument()
  expect(activityAsked).toContain('7')
})

test('a card with money cannot be closed, and its balance is reloaded', async () => {
  close = () => { mine = [card(7, '2207', '120.00')]; return json(409, { code: 'CARD_HAS_BALANCE' }) } // money arrived meanwhile
  open('/cards/7')
  fireEvent.click(await screen.findByRole('button', { name: 'Close card' }))
  const dialog = await screen.findByRole('dialog', { name: 'Close this card?' })
  fireEvent.click(within(dialog).getByRole('button', { name: 'Close card' }))
  expect(await within(dialog).findByText(/Move the money to another card first/)).toBeInTheDocument()
  expect(document.querySelector('[aria-busy="true"]')).toBeNull() // quiet: no skeleton
  expect(await screen.findByText(/120\.00/)).toBeInTheDocument()
})

test('a failed quiet reload keeps the card shown', async () => {
  close = () => { one = () => json(500, {}); return json(409, { code: 'CARD_HAS_BALANCE' }) }
  open('/cards/7')
  fireEvent.click(await screen.findByRole('button', { name: 'Close card' }))
  const dialog = await screen.findByRole('dialog', { name: 'Close this card?' })
  fireEvent.click(within(dialog).getByRole('button', { name: 'Close card' }))
  expect(await within(dialog).findByText(/Move the money to another card first/)).toBeInTheDocument()
  await new Promise((r) => setTimeout(r, 20))
  expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('2207')
  expect(document.querySelector('[aria-busy="true"]')).toBeNull()
})

test('closing an empty card goes back to the list', async () => {
  mine = [card(7, '2207')]
  close = () => { mine = []; return ok(null) }
  const router = open('/cards/7')
  fireEvent.click(await screen.findByRole('button', { name: 'Close card' }))
  fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Close card' }))
  expect(await screen.findByText('No cards yet')).toBeInTheDocument()
  expect(router.state.location.pathname).toBe('/cards')
  expect(screen.getByRole('heading', { level: 1 })).toHaveFocus()
})

test('an unknown or closed card says so', async () => {
  open('/cards/99')
  expect(await screen.findByText('This card does not exist or was closed.')).toBeInTheDocument()
})

test('a failed close says so, and a card closed elsewhere still goes back to the list', async () => {
  close = () => json(500, {})
  const router = open('/cards/7')
  fireEvent.click(await screen.findByRole('button', { name: 'Close card' }))
  const dialog = await screen.findByRole('dialog')
  fireEvent.click(within(dialog).getByRole('button', { name: 'Close card' }))
  expect(await within(dialog).findByText(/The card was not closed/)).toBeInTheDocument()
  close = () => json(404, { code: 'NOT_FOUND' })
  fireEvent.click(within(dialog).getByRole('button', { name: 'Close card' }))
  await vi.waitFor(() => expect(router.state.location.pathname).toBe('/cards'))
})

test('a non-numeric card id asks nothing and says not found', async () => {
  open('/cards/abc')
  expect(await screen.findByText('This card does not exist or was closed.')).toBeInTheDocument()
  expect(activityAsked).toHaveLength(0)
})

test.each([
  [409, 'CARD_LIMIT', {}, 'You have the most cards an account can have. Close one to open another.'],
  [429, 'CARD_ISSUE_LIMIT', { 'Retry-After': '5400' }, 'Too many new cards today. Try again in 2 h.'],
])('%s %s explains the card limit', async (status, code, headers, text) => {
  issue = () => new Response(JSON.stringify({ code }), { status, headers: { 'Content-Type': 'application/json', ...headers } })
  render(<RouterProvider router={createMemoryRouter(routes, { initialEntries: ['/cards'] })} />)
  fireEvent.click(await screen.findByRole('button', { name: 'Issue a card' }))
  expect(await screen.findByRole('alert')).toHaveTextContent(text)
})
