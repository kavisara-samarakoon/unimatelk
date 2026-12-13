import { createRoot } from 'react-dom/client'
import { BrowserRouter, Link } from 'react-router'
import '@fontsource-variable/inter/wght.css'
import '../styles/tokens.css'
import '../styles/app.css'
import '../styles/fluid-components.css'
import '../styles/living-interface.css'
import '../styles/motion-accessibility.css'
import { EnrollmentPanel } from '../components/EnrollmentPanel'
import { VerifyEmailPage, type EnrollmentGrant } from '../pages/VerifyEmailPage'
import { ConfirmEmailChangePage } from '../pages/ConfirmEmailChangePage'
import { ConfirmAccountDeletionPage } from '../pages/ConfirmAccountDeletionPage'

declare global {
  interface Window {
    startVerification?: (show: (token: string | null) => void) => void
  }
}

const root = createRoot(document.getElementById('root')!)
const verificationPath = /^\/welcome\/verify-email\/?$/.test(window.location.pathname)
const emailChangePath = /^\/welcome\/confirm-email-change\/?$/.test(window.location.pathname)
const accountDeletionPath = /^\/welcome\/confirm-account-deletion\/?$/.test(window.location.pathname)
let grant: EnrollmentGrant | undefined
let ceremony = 0

function show(token: string | null) {
  grant?.clear()
  const controller = new AbortController()
  grant = {
    token,
    signal: controller.signal,
    clear() {
      this.token = null
      controller.abort()
    },
  }

  root.render(
    <BrowserRouter basename={import.meta.env.BASE_URL}>
      {verificationPath ? <VerifyEmailPage key={++ceremony} grant={grant} />
        : emailChangePath ? <ConfirmEmailChangePage key={++ceremony} grant={grant} />
          : accountDeletionPath ? <ConfirmAccountDeletionPage key={++ceremony} grant={grant} /> : (
        <EnrollmentPanel title="Account migration unavailable" standalone>
          <p className="entry-muted">Account migration is currently unavailable. Older accounts may require additional help to restore access.</p>
          <p className="entry-switch"><Link to="/signin" reloadDocument>Back to sign in</Link></p>
        </EnrollmentPanel>
      )}
    </BrowserRouter>,
  )
}

if (window.startVerification) window.startVerification(show)
else show(null)
window.addEventListener('pagehide', () => grant?.clear())
