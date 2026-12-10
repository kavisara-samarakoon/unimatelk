/* global localStorage, document, matchMedia */
{
  let theme = 'dark'
  try {
    const saved = localStorage.getItem('unimatelk-theme')
    if (saved === 'light' || saved === 'dark') theme = saved
    else if (saved === 'system') {
      theme = matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light'
      localStorage.setItem('unimatelk-theme', theme)
    }
  } catch {
    // Apply the resolved theme even when persistence is unavailable.
  }
  document.documentElement.dataset.theme = theme
  let motionOff = false
  try { motionOff = localStorage.getItem('unimatelk-interface-animations') === 'off' } catch { /* Use the system setting. */ }
  document.documentElement.dataset.interfaceMotion =
    motionOff || !matchMedia('(prefers-reduced-motion: no-preference) and (forced-colors: none)').matches ? 'off' : 'on'
}
