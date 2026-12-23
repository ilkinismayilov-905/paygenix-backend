import { createBrowserRouter } from 'react-router'
import { PublicOnly, RequireAdmin, RequireAuth } from './routes/guards'
import RouteError from './routes/RouteError'

const page = (load: () => Promise<{ default: React.ComponentType }>) => async () => ({ Component: (await load()).default })

// Each page is its own chunk.
export const routes = [
  {
    errorElement: <RouteError />,
    children: [
      {
        element: <PublicOnly />,
        children: [
          { path: '/sign-in', lazy: page(() => import('./routes/SignIn')) },
          { path: '/sign-up', lazy: page(() => import('./routes/SignUp')) },
          { path: '/reset-password', lazy: page(() => import('./routes/ResetPassword')) },
        ],
      },
      { path: '/oauth2/callback', lazy: page(() => import('./routes/OAuthCallback')) },
      { path: '/security/sign-out', lazy: page(() => import('./routes/RevokeSessions')) },
      // readable signed in or not, and before pending Terms are accepted
      { path: '/legal/terms', lazy: async () => ({ Component: (await import('./routes/LegalPage')).Terms }) },
      { path: '/legal/privacy', lazy: async () => ({ Component: (await import('./routes/LegalPage')).Privacy }) },
      {
        element: <RequireAuth />,
        children: [{
          lazy: page(() => import('./routes/AppShell')),
          children: [
            { path: '/', lazy: page(() => import('./routes/Home')) },
            { path: '/cards', lazy: page(() => import('./routes/Cards')) },
            { path: '/cards/:id', lazy: page(() => import('./routes/CardDetail')) },
            { path: '/transfer', lazy: page(() => import('./routes/Transfer')) },
            { path: '/pay', lazy: page(() => import('./routes/Pay')) },
            { path: '/top-up', lazy: page(() => import('./routes/TopUp')) },
            { path: '/top-up/return', lazy: page(() => import('./routes/TopUpReturn')) },
            { path: '/settings/profile', lazy: page(() => import('./routes/Profile')) },
            { path: '/pin/setup', lazy: page(() => import('./routes/PinSetup')) },
            { path: '/settings/pin', lazy: page(() => import('./routes/ChangePin')) },
            { path: '/settings/password', lazy: page(() => import('./routes/ChangePassword')) },
            { path: '/settings/email', lazy: page(() => import('./routes/ChangeEmail')) },
            { path: '/settings/sessions', lazy: page(() => import('./routes/Sessions')) },
            { path: '/help/report', lazy: page(() => import('./routes/ReportProblem')) },
            { path: '/settings/verify', lazy: page(() => import('./routes/Verify')) },
            {
              element: <RequireAdmin />,
              children: [
                { path: '/admin/kyc', lazy: page(() => import('./routes/AdminKyc')) },
                { path: '/admin/kyc/:id', lazy: page(() => import('./routes/AdminKycReview')) },
                { path: '/admin/stories', lazy: page(() => import('./routes/AdminStories')) },
                { path: '/admin/reports', lazy: page(() => import('./routes/AdminReports')) },
                { path: '/admin/users', lazy: page(() => import('./routes/AdminUsers')) },
              ],
            },
          ],
        }],
      },
      { path: '*', lazy: page(() => import('./routes/NotFound')) },
    ],
  },
]

export const router = createBrowserRouter(routes)
