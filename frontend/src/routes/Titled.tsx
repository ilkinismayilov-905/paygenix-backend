import { useEffect } from 'react'
import { Outlet, useMatches } from 'react-router'
import { t, type MessageKey } from '../i18n'

/** Names the browser tab after the open page: each route says its title in `handle` (src/router.tsx). */
export default function Titled() {
  const handle = useMatches().at(-1)?.handle as { title?: MessageKey } | undefined
  const key = handle?.title ?? 'app.name'
  useEffect(() => {
    document.title = key === 'app.name' ? t(key) : `${t(key)} · ${t('app.name')}`
  }, [key])
  return <Outlet />
}
