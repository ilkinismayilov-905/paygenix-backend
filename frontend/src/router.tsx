import { createBrowserRouter } from 'react-router'
import { PublicOnly, RequireAdmin, RequireAuth } from './routes/guards'
import RouteError from './routes/RouteError'
import Titled from './routes/Titled'
import type { MessageKey } from './i18n'

const page = (load: () => Promise<{ default: React.ComponentType }>) => async () => ({ Component: (await load()).default })

// The browser tab title (Titled): a fixed text, never a name or card number.
const title = (key: MessageKey) => ({ title: key })

// Each page is its own chunk.
export const routes = [
  {
    element: <Titled />,
    errorElement: <RouteError />,
    children: [
      {
        element: <PublicOnly />,
        children: [
          { path: '/sign-in', handle: title('signIn.title'), lazy: page(() => import('./routes/SignIn')) },
          { path: '/sign-up', handle: title('signUp.title'), lazy: page(() => import('./routes/SignUp')) },
          { path: '/reset-password', handle: title('password.resetTitle'), lazy: page(() => import('./routes/ResetPassword')) },
        ],
      },
      { path: '/oauth2/callback', handle: title('signIn.title'), lazy: page(() => import('./routes/OAuthCallback')) },
      { path: '/security/sign-out', handle: title('revokeLink.title'), lazy: page(() => import('./routes/RevokeSessions')) },
      // readable signed in or not, and before pending Terms are accepted
      { path: '/legal/terms', handle: title('signUp.terms'), lazy: async () => ({ Component: (await import('./routes/LegalPage')).Terms }) },
      { path: '/legal/privacy', handle: title('signUp.privacy'), lazy: async () => ({ Component: (await import('./routes/LegalPage')).Privacy }) },
      {
        element: <RequireAuth />,
        children: [{
          lazy: page(() => import('./routes/AppShell')),
          children: [
            { path: '/', handle: title('app.name'), lazy: page(() => import('./routes/Home')) },
            { path: '/cards', handle: title('cards.title'), lazy: page(() => import('./routes/Cards')) },
            { path: '/cards/:id', handle: title('cards.title'), lazy: page(() => import('./routes/CardDetail')) },
            { path: '/transfer', handle: title('transfer.title'), lazy: page(() => import('./routes/Transfer')) },
            { path: '/pay', handle: title('pay.title'), lazy: page(() => import('./routes/Pay')) },
            { path: '/top-up', handle: title('topUp.title'), lazy: page(() => import('./routes/TopUp')) },
            { path: '/top-up/return', handle: title('topUp.title'), lazy: page(() => import('./routes/TopUpReturn')) },
            { path: '/settings/profile', handle: title('profile.title'), lazy: page(() => import('./routes/Profile')) },
            { path: '/pin/setup', handle: title('pinSetup.title'), lazy: page(() => import('./routes/PinSetup')) },
            { path: '/settings/pin', handle: title('changePin.title'), lazy: page(() => import('./routes/ChangePin')) },
            { path: '/settings/password', handle: title('password.changeTitle'), lazy: page(() => import('./routes/ChangePassword')) },
            { path: '/settings/email', handle: title('changeEmail.title'), lazy: page(() => import('./routes/ChangeEmail')) },
            { path: '/settings/sessions', handle: title('sessions.title'), lazy: page(() => import('./routes/Sessions')) },
            { path: '/help/report', handle: title('report.title'), lazy: page(() => import('./routes/ReportProblem')) },
            { path: '/settings/verify', handle: title('verify.title'), lazy: page(() => import('./routes/Verify')) },
            {
              element: <RequireAdmin />,
              children: [
                { path: '/admin/kyc', handle: title('admin.kycTitle'), lazy: page(() => import('./routes/AdminKyc')) },
                { path: '/admin/kyc/:id', handle: title('admin.kycTitle'), lazy: page(() => import('./routes/AdminKycReview')) },
                { path: '/admin/stories', handle: title('promo.title'), lazy: page(() => import('./routes/AdminStories')) },
                { path: '/admin/reports', handle: title('admin.nav.reports'), lazy: page(() => import('./routes/AdminReports')) },
                { path: '/admin/users', handle: title('admin.nav.users'), lazy: page(() => import('./routes/AdminUsers')) },
              ],
            },
          ],
        }],
      },
      { path: '*', handle: title('notFound.title'), lazy: page(() => import('./routes/NotFound')) },
    ],
  },
]

export const router = createBrowserRouter(routes)
