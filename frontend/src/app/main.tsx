import { StrictMode } from 'react'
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
import { RequireAuth, SessionProvider } from '../lib/session'
import { AdminPage } from '../pages/AdminPage'
import { StaffSecurityPage } from '../pages/StaffSecurityPage'
import { DashboardPage } from '../pages/DashboardPage'
import { DiscoverPage } from '../pages/DiscoverPage'
import { FriendsPage } from '../pages/FriendsPage'
import { LandingPage } from '../pages/LandingPage'
import { MessagesPage } from '../pages/MessagesPage'
import { NotificationsPage } from '../pages/NotificationsPage'
import { OnboardingPage } from '../pages/OnboardingPage'
import { PreferencesPage } from '../pages/PreferencesPage'
import { ProfileDraftProvider } from '../lib/profileDraft'
import { ProfilePage } from '../pages/ProfilePage'
import { PublicProfilePage } from '../pages/PublicProfilePage'
import { RegisterPage } from '../pages/RegisterPage'
import { RequestsPage } from '../pages/RequestsPage'
import { SafetyPage } from '../pages/SafetyPage'
import { SignInPage } from '../pages/SignInPage'
import { ForgotPasswordPage, ResetPasswordPage } from '../pages/PasswordRecoveryPages'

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
              <Route path="/friends" element={<RequireAuth><FriendsPage /></RequireAuth>} />
              <Route path="/requests" element={<RequireAuth><RequestsPage /></RequireAuth>} />
              <Route path="/messages" element={<RequireAuth><MessagesPage /></RequireAuth>} />
              <Route path="/messages/:roomId" element={<RequireAuth><MessagesPage /></RequireAuth>} />
              <Route path="/notifications" element={<RequireAuth><NotificationsPage /></RequireAuth>} />
              <Route path="/safety" element={<RequireAuth><SafetyPage /></RequireAuth>} />
              <Route path="/staff-security" element={<RequireAuth><StaffSecurityPage /></RequireAuth>} />
              <Route path="/admin" element={<RequireAuth><AdminPage /></RequireAuth>} />
              <Route path="/people/:userId" element={<RequireAuth><PublicProfilePage /></RequireAuth>} />
              <Route path="*" element={<NotFoundPage />} />
            </Routes>
          </MessageComposerProvider>
        </ProfileDraftProvider>
      </SessionProvider>
    </BrowserRouter>
  </StrictMode>,
)
