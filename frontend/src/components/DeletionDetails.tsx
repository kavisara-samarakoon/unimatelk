export function DeletionConsequences() {
  return <div className="app-stack-sm">
    <p>Closing your account is permanent. Your profile, photos, preferences, and connections will be removed. All UniMateLK sessions will end.</p>
    <p>People who can still access a shared conversation can read past messages under the name “Deleted account.” The contents of those messages are preserved.</p>
    <p>Profile media access ends when your account closes. File cleanup runs afterward, and backup copies may remain until they expire.</p>
  </div>
}

export function DeletionAcknowledgement({ id, disabled, checked, onChange }: {
  id: string; disabled: boolean; checked: boolean; onChange: (checked: boolean) => void
}) {
  return <label htmlFor={id} className="account-deletion-acknowledgement">
    <input id={id} type="checkbox" required disabled={disabled} checked={checked} onChange={event => onChange(event.target.checked)} />
    <span>I understand that my account will be permanently closed.</span>
  </label>
}
