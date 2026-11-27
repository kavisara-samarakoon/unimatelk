import type { ComponentProps } from 'react'

export function Arrow({ diagonal = false }: { diagonal?: boolean }) {
  return (
    <svg aria-hidden="true" width="22" height="22" viewBox="0 0 24 24" fill="none">
      <path d={diagonal ? 'M6 18 17 7M7 7h10v10' : 'M4 12h15m-7-7 7 7-7 7'}
        stroke="currentColor" strokeWidth="2.8" />
    </svg>
  )
}

export function Action({ children, kind = 'primary', ...props }:
  ComponentProps<'a'> & { kind?: 'primary' | 'secondary' }) {
  return (
    <a {...props} className={'action action--' + kind}>
      {children}<Arrow diagonal={kind === 'primary'} />
    </a>
  )
}
