import { getLocale } from './index'

// Chrome ships no Azerbaijani date names (it prints "2026 M12 3"), so the months are ours.
const AZ_MONTHS = ['yanvar', 'fevral', 'mart', 'aprel', 'may', 'iyun', 'iyul', 'avqust', 'sentyabr', 'oktyabr', 'noyabr', 'dekabr']
const two = (n: number) => String(n).padStart(2, '0')

function parse(iso?: string): Date | null {
  const d = new Date(iso ?? '')
  return Number.isNaN(d.getTime()) ? null : d
}

/** Day of a moment, in the reader's time zone. */
export function formatDate(iso?: string): string {
  const d = parse(iso)
  if (!d) return ''
  if (getLocale() === 'az') return `${d.getDate()} ${AZ_MONTHS[d.getMonth()]} ${d.getFullYear()}`
  return new Intl.DateTimeFormat('en', { dateStyle: 'medium' }).format(d)
}

/** Day and time of a moment, in the reader's time zone. */
export function formatDateTime(iso?: string): string {
  const d = parse(iso)
  if (!d) return ''
  if (getLocale() === 'az') return `${formatDate(iso)}, ${two(d.getHours())}:${two(d.getMinutes())}`
  return new Intl.DateTimeFormat('en', { dateStyle: 'medium', timeStyle: 'short' }).format(d)
}

/** A calendar day without a time ("2026-05-01"): the same day in every time zone. */
export function formatDay(day?: string): string {
  const d = parse(day)
  if (!d) return ''
  if (getLocale() === 'az') return `${d.getUTCDate()} ${AZ_MONTHS[d.getUTCMonth()]} ${d.getUTCFullYear()}`
  return new Intl.DateTimeFormat('en', { dateStyle: 'long', timeZone: 'UTC' }).format(d)
}
