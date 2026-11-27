import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { BrowserRouter, Route, Routes } from 'react-router'
import '@fontsource-variable/inter/wght.css'
import '../styles/tokens.css'
import '../styles/landing.css'
import { LandingPage } from '../pages/LandingPage'

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <BrowserRouter basename={import.meta.env.BASE_URL}>
      <Routes><Route index element={<LandingPage />} /></Routes>
    </BrowserRouter>
  </StrictMode>,
)
