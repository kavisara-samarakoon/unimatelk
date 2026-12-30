import { lazy, StrictMode, Suspense } from 'react'
import { createRoot } from 'react-dom/client'
import { BrowserRouter, Link, Route, Routes } from 'react-router'
import '@fontsource-variable/inter/wght.css'
import '../styles/tokens.css'
import '../styles/landing.css'
import '../styles/app.css'
import '../styles/fluid-components.css'
import '../styles/living-interface.css'
import '../styles/premium-motion.css'
import '../styles/motion-accessibility.css'
import { MessageComposerProvider } from '../lib/messageComposer'
import { ChatWorkspaceProvider } from '../lib/chatWorkspace'
import { RequireAuth, SessionProvider } from '../lib/session'
import { ConnectionsPage } from '../pages/ConnectionsPage'
import { DashboardPage } from '../pages/DashboardPage'
import { DiscoverPage } from '../pages/DiscoverPage'
import { LandingPage } from '../pages/LandingPage'
import { MessagesPage } from '../pages/MessagesPage'
import { NotificationsPage } from '../pages/NotificationsPage'
import { ProfileDraftProvider } from '../lib/profileDraft'
import { SignInPage } from '../pages/SignInPage'
import { ForgotPasswordPage, ResetPasswordPage } from '../pages/PasswordRecoveryPages'

const AdminPage = lazy(() => import('../pages/AdminPage').then(module => ({ default: module.AdminPage })))
const StaffSecurityPage = lazy(() => import('../pages/StaffSecurityPage').then(module => ({ default: module.StaffSecurityPage })))
const OnboardingPage = lazy(() => import('../pages/OnboardingPage').then(module => ({ default: module.OnboardingPage })))
const PreferencesPage = lazy(() => import('../pages/PreferencesPage').then(module => ({ default: module.PreferencesPage })))
const ProfilePage = lazy(() => import('../pages/ProfilePage').then(module => ({ default: module.ProfilePage })))
const PublicProfilePage = lazy(() => import('../pages/PublicProfilePage').then(module => ({ default: module.PublicProfilePage })))
const RegisterPage = lazy(() => import('../pages/RegisterPage').then(module => ({ default: module.RegisterPage })))
const SafetyPage = lazy(() => import('../pages/SafetyPage').then(module => ({ default: module.SafetyPage })))

function NotFoundPage() {
  return (
    <div className="auth-shell">
      <main id="main-content" className="auth-main" tabIndex={-1}>
        <section className="auth-card">
          <p className="app-eyebrow">UniMateLK</p>
          <h1 className="auth-title">Page not found</h1>
          <p className="app-muted">The page you opened does not exist in this workspace.</p>
          <div className="btn-row">
            <Link to="/" className="btn btn--primary btn--sm">Go to Landing</Link>
            <Link to="/dashboard" className="btn btn--secondary btn--sm">Open Dashboard</Link>
          </div>
        </section>
      </main>
    </div>
  )
}

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <BrowserRouter basename={import.meta.env.BASE_URL}>
      <SessionProvider>
        <ProfileDraftProvider>
          <MessageComposerProvider>
            <ChatWorkspaceProvider>
              <Suspense fallback={<main className="app-main" role="status">Loading page…</main>}>
                <Routes>
                  <Route index element={<LandingPage />} />
                  <Route path="/signin" element={<SignInPage />} />
                  <Route path="/forgot-password" element={<ForgotPasswordPage />} />
                  <Route path="/reset-password" element={<ResetPasswordPage />} />
                  <Route path="/register" element={<RegisterPage />} />
                  <Route path="/onboarding" element={<RequireAuth><OnboardingPage /></RequireAuth>} />
                  <Route path="/dashboard" element={<RequireAuth><DashboardPage /></RequireAuth>} />
                  <Route path="/profile" element={<RequireAuth><ProfilePage /></RequireAuth>} />
                  <Route path="/preferences" element={<RequireAuth><PreferencesPage /></RequireAuth>} />
                  <Route path="/discover" element={<RequireAuth><DiscoverPage /></RequireAuth>} />
                  <Route path="/friends" element={<RequireAuth><ConnectionsPage /></RequireAuth>} />
                  <Route path="/requests" element={<RequireAuth><ConnectionsPage /></RequireAuth>} />
                  <Route path="/messages" element={<RequireAuth><MessagesPage /></RequireAuth>} />
                  <Route path="/messages/:roomId" element={<RequireAuth><MessagesPage /></RequireAuth>} />
                  <Route path="/notifications" element={<RequireAuth><NotificationsPage /></RequireAuth>} />
                  <Route path="/safety" element={<RequireAuth><SafetyPage /></RequireAuth>} />
                  <Route path="/staff-security" element={<RequireAuth><StaffSecurityPage /></RequireAuth>} />
                  <Route path="/admin" element={<RequireAuth><AdminPage /></RequireAuth>} />
                  <Route path="/people/:userId" element={<RequireAuth><PublicProfilePage /></RequireAuth>} />
                  <Route path="*" element={<NotFoundPage />} />
                </Routes>
              </Suspense>
            </ChatWorkspaceProvider>
          </MessageComposerProvider>
        </ProfileDraftProvider>
      </SessionProvider>
    </BrowserRouter>
  </StrictMode>,
)
