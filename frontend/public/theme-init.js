/* global localStorage, document, matchMedia */
{
  let preference
  try {
    preference = localStorage.getItem('unimatelk-theme')
  } catch {
    // Storage can be disabled by the browser.
  }
  document.documentElement.dataset.theme = preference === 'light' || preference === 'dark'
    ? preference : matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light'
}
