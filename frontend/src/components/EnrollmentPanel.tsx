import { useEffect, useRef, type ReactNode } from 'react'
import { EntryLayout } from './EntryLayout'

export function EnrollmentPanel({ title, standalone = false, brandOnly = false, headingClassName, children }: {
  title: string; standalone?: boolean; brandOnly?: boolean; headingClassName?: string; children: ReactNode
}) {
  const heading = useRef<HTMLHeadingElement>(null)
  useEffect(() => {
    document.title = `${title} — UniMateLK`
    heading.current?.focus()
  }, [title])

  return (
    <EntryLayout kind="register" standalone={standalone} brandOnly={brandOnly}>
      <section className="entry-panel" aria-labelledby="enrollment-title">
        <div className="entry-panel-heading">
          <h1 id="enrollment-title" className={headingClassName ? `entry-title ${headingClassName}` : 'entry-title'} ref={heading} tabIndex={-1}>{title}</h1>
        </div>
        {children}
      </section>
    </EntryLayout>
  )
}
