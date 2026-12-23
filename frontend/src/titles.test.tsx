import { render, screen, waitFor } from '@testing-library/react'
import { createMemoryRouter, matchRoutes, RouterProvider, type RouteObject } from 'react-router'
import { afterEach, expect, test, vi } from 'vitest'
import { signedOut } from './auth/session'
import { en } from './i18n/en'
import { routes } from './router'

afterEach(() => { vi.unstubAllGlobals(); signedOut() })

const paths = (rs: RouteObject[]): string[] => rs.flatMap((r) => [...(r.path ? [r.path] : []), ...paths(r.children ?? [])])

test('every page names itself in the tab', () => {
  const all = paths(routes)
  expect(all.length).toBeGreaterThan(20)
  for (const path of all) {
    const leaf = matchRoutes(routes as RouteObject[], path === '*' ? '/no-such-page' : path.replace(':id', '1'))!.at(-1)!.route
    expect(en, path).toHaveProperty([(leaf.handle as { title?: string } | undefined)?.title ?? 'none'])
  }
})

test('the tab title follows the page', async () => {
  signedOut()
  vi.stubGlobal('fetch', async () => new Response('{}', { status: 404 }))
  const router = createMemoryRouter(routes, { initialEntries: ['/sign-in'] })
  render(<RouterProvider router={router} />)
  await screen.findByRole('heading', { name: 'Sign in' })
  await waitFor(() => expect(document.title).toBe('Sign in · Paygenix'))
  await router.navigate('/legal/terms')
  await waitFor(() => expect(document.title).toBe('Terms · Paygenix'))
})
