import type { ComponentProps, ReactNode } from 'react'
import { Link } from 'react-router'

export function Arrow({ diagonal = false }: { diagonal?: boolean }) {
  return (
    <svg aria-hidden="true" width="22" height="22" viewBox="0 0 24 24" fill="none">
      <path d={diagonal ? 'M6 18 17 7M7 7h10v10' : 'M4 12h15m-7-7 7 7-7 7'}
        stroke="currentColor" strokeWidth="2.8" />
    </svg>
  )
}

type ActionBase = {
  children: ReactNode
  kind?: 'primary' | 'secondary'
}

export function Action({
  children,
  kind = 'primary',
  to,
  href,
  ...props
}: ActionBase &
  Omit<ComponentProps<'a'>, 'href'> & {
    to?: string
    href?: string
  }) {
  const className = 'action action--' + kind
  const content = (
    <>
      {children}
      <Arrow diagonal={kind === 'primary'} />
    </>
  )
  if (to !== undefined) {
    return (
      <Link to={to} className={className} {...props}>
        {content}
      </Link>
    )
  }
  return (
    <a href={href} className={className} {...props}>
      {content}
    </a>
  )
}
