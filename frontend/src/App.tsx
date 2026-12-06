import { RouterProvider } from 'react-router'
import { refresh } from './auth/session'
import { router } from './router'

// A page load starts signed out in memory; the refresh cookie (if any) restores the session.
void refresh()

export default function App() {
  return <RouterProvider router={router} />
}
