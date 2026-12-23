import { afterEach, expect, test, vi } from 'vitest'

const load = async (locale: string) => {
  localStorage.setItem('paygenix-locale', locale)
  vi.resetModules()
  return import('./dates')
}
afterEach(() => localStorage.removeItem('paygenix-locale'))
const plain = (s: string) => s.replace(/\u202f/g, ' ')

test('English dates', async () => {
  const d = await load('en')
  expect(plain(d.formatDateTime('2026-12-03T16:09:00'))).toBe('Dec 3, 2026, 4:09 PM')
  expect(d.formatDate('2026-12-03T16:09:00')).toBe('Dec 3, 2026')
  expect(d.formatDay('2026-05-01')).toBe('May 1, 2026')
})

// Chrome has no Azerbaijani month names ("2026 M12 3"), so they are ours and must not come from Intl
test('Azerbaijani dates use our own month names and a 24-hour clock', async () => {
  const d = await load('az')
  expect(d.formatDateTime('2026-12-03T16:09:00')).toBe('3 dekabr 2026, 16:09')
  expect(d.formatDateTime('2026-08-31T00:05:00')).toBe('31 avqust 2026, 00:05')
  expect(d.formatDate('2026-01-15T10:00:00')).toBe('15 yanvar 2026')
  expect(d.formatDay('2026-05-01')).toBe('1 may 2026')
})

test('a missing or broken date is empty', async () => {
  const d = await load('az')
  expect(d.formatDateTime(undefined)).toBe('')
  expect(d.formatDate('nonsense')).toBe('')
  expect(d.formatDay('')).toBe('')
})
