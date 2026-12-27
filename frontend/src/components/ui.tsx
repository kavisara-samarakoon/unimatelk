import { CoastalCheck, CoastalSweep } from './CoastalSuccess'
import { useEffect, useId, useRef, useState, type ButtonHTMLAttributes, type ReactNode } from 'react'

export function BrandMark() {
  return (
    <svg aria-hidden="true" width="22" height="22" viewBox="0 0 38 38" fill="none" className="app-brand-mark">
      <path d="M19 2v34M2 19h34M7 7l24 24M7 31 31 7" stroke="currentColor" strokeWidth="3.3" />
    </svg>
  )
}

export function BrandWordmark() {
  return (
    <>
      <BrandMark />
      <span>
        UniMate<span className="app-brand-accent">LK</span>
      </span>
    </>
  )
}

export function Button({
  kind = 'primary',
  size = 'md',
  fullWidth = false,
  loading = false,
  successSweep = false,
  children,
  className = '',
  disabled,
  ...props
}: ButtonHTMLAttributes<HTMLButtonElement> & {
  kind?: 'primary' | 'secondary' | 'ghost' | 'danger'
  size?: 'md' | 'sm'
  fullWidth?: boolean
  loading?: boolean
  successSweep?: boolean
}) {
  const classes = [
    'btn',
    `btn--${kind}`,
    size === 'sm' ? 'btn--sm' : '',
    fullWidth ? 'btn--full' : '',
    className,
  ]
    .filter(Boolean)
    .join(' ')

  return (
    <button
      {...props}
      className={classes}
      disabled={disabled || loading}
      aria-busy={loading || undefined}
    >
      {children}
      {successSweep && !loading && <CoastalSweep />}
    </button>
  )
}

export function StatusBanner({
  kind = 'info',
  confirmed = false,
  title,
  children,
}: {
  kind?: 'info' | 'success' | 'warning' | 'danger'
  confirmed?: boolean
  title?: string
  children: ReactNode
}) {
  const role = kind === 'danger' || kind === 'warning' ? 'alert' : 'status'
  return (
    <div className={`banner banner--${kind}`} role={role}>
      {kind === 'success' && confirmed && <CoastalCheck />}
      {title && <strong>{title}</strong>}
      <div>{children}</div>
    </div>
  )
}

export function Field({
  label,
  htmlFor,
  hint,
  error,
  rightLabel,
  span2 = false,
  children,
}: {
  label: string
  htmlFor: string
  hint?: string
  error?: string
  rightLabel?: ReactNode
  span2?: boolean
  children: ReactNode
}) {
  return (
    <div className={span2 ? 'field field--span2' : 'field'}>
      <div className="field-label-row">
        <label className="field-label" htmlFor={htmlFor}>{label}</label>
        {rightLabel}
      </div>
      {children}
      {error && (
        <p className="field-error" id={`${htmlFor}-error`} role="alert">
          {error}
        </p>
      )}
      {hint && (
        <p className="field-hint" id={`${htmlFor}-hint`}>
          {hint}
        </p>
      )}
    </div>
  )
}

type AvatarProps = {
  src?: string | null
  name: string
  size?: 'sm' | 'md' | 'lg'
  loading?: 'eager' | 'lazy'
}

export function Avatar(props: AvatarProps) {
  // A new image gets a new DOM node and an independent error handler.
  return <AvatarImage key={props.src} {...props} />
}

function AvatarImage({ src, name, size = 'md', loading }: AvatarProps) {
  const [failed, setFailed] = useState(false)
  const image = failed ? null : src
  const initials = name
    .trim()
    .split(/\s+/)
    .slice(0, 2)
    .map((part) => part.charAt(0).toUpperCase())
    .join('') || '?'

  return (
    <span className={`avatar avatar--${size}`} aria-hidden={!image}>
      {image ? <img src={image} alt={`${name} avatar`} loading={loading} onError={() => setFailed(true)} /> : <span>{initials}</span>}
    </span>
  )
}

export function EmptyState({
  title,
  description,
  action,
}: {
  title: string
  description: string
  action?: ReactNode
}) {
  return (
    <div className="empty-state">
      <h3 className="app-h3">{title}</h3>
      <p className="app-muted">{description}</p>
      {action}
    </div>
  )
}

export function SkeletonCard() {
  return (
    <div className="app-card app-stack-sm" aria-hidden="true">
      <div className="skeleton skeleton-title" />
      <div className="skeleton skeleton-line" />
      <div className="skeleton skeleton-line short" />
    </div>
  )
}

export function ModalDialog({
  open,
  title,
  onClose,
  children,
  className = '',
  dismissible = true,
}: {
  open: boolean
  title: string
  onClose: () => void
  children: ReactNode
  className?: string
  dismissible?: boolean
}) {
  const dialogRef = useRef<HTMLDialogElement>(null)
  const headingId = useId()

  useEffect(() => {
    const dialog = dialogRef.current
    if (!dialog) return
    if (open && !dialog.open) {
      dialog.showModal()
    } else if (!open && dialog.open) {
      dialog.close()
    }
  }, [open])

  return (
    <dialog
      ref={dialogRef}
      className={`app-dialog ${className}`.trimEnd()}
      aria-labelledby={headingId}
      onClose={onClose}
      onCancel={(event) => {
        if (!dismissible) event.preventDefault()
      }}
      onClick={(event) => {
        if (dismissible && event.target === dialogRef.current) onClose()
      }}
    >
      <div className="app-dialog-head">
        <h2 id={headingId} className="app-h2">{title}</h2>
        <button
          type="button"
          className="btn btn--ghost btn--sm"
          onClick={onClose}
          disabled={!dismissible}
          aria-label={`Close ${title}`}
        >
          Close
        </button>
      </div>
      {children}
    </dialog>
  )
}
