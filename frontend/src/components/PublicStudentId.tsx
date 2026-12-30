import { useEffect, useState } from 'react'
import { api } from '../lib/api'
import { Button } from './ui'

export function PublicStudentId() {
  const [attempt, setAttempt] = useState(0)
  const [id, setId] = useState<string | null | undefined>(undefined)
  const [notice, setNotice] = useState('')

  useEffect(() => {
    const controller = new AbortController()
    api.myPublicId(controller.signal).then(
      result => { if (!controller.signal.aborted) setId(result?.publicId ?? null) },
      () => { if (!controller.signal.aborted) setId(null) },
    )
    return () => controller.abort()
  }, [attempt])

  async function copy(value: string) {
    try {
      await navigator.clipboard.writeText(value)
      setNotice('UniMateLK ID copied.')
    } catch {
      setNotice('Could not copy automatically. Select the ID to copy it.')
    }
  }

  return <section className="skybridge-public-id" aria-label="UniMateLK ID">
    <strong>UniMateLK ID</strong>
    {id === undefined ? <span>Loading ID…</span> : id === null ? <>
      <span>Your ID could not be loaded.</span>
      <Button type="button" kind="secondary" onClick={() => { setId(undefined); setAttempt(value => value + 1) }}>Retry ID</Button>
    </> : <div><code>{id}</code><Button type="button" kind="secondary" onClick={() => void copy(id)}>Copy ID</Button></div>}
    <span role="status">{notice}</span>
  </section>
}
