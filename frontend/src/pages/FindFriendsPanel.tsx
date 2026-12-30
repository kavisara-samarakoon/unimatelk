import { useEffect, useState, type FormEvent } from 'react'
import { Link } from 'react-router'
import { Button, StatusBanner } from '../components/ui'
import { api, ApiError, type DirectoryResults } from '../lib/api'
import { safeAvatarUrl } from '../lib/media'

type Mode = 'keyword' | 'publicId'
type Search = { mode: Mode; value: string; page: number }

export function FindFriendsPanel() {
  const [mode, setMode] = useState<Mode>('keyword')
  const [value, setValue] = useState('')
  const [query, setQuery] = useState<Search | null>(null)
  const [result, setResult] = useState<{ query: Search; data?: DirectoryResults; error?: string } | null>(null)
  const completed = result?.query === query ? result : null
  const loading = query !== null && completed === null

  useEffect(() => {
    if (!query) return
    const controller = new AbortController()
    api.discoverStudents(query.mode, query.value, query.page, controller.signal).then(
      data => { if (!controller.signal.aborted) setResult({ query, data }) },
      error => {
        if (controller.signal.aborted) return
        const message = error instanceof ApiError ? {
          400: query.mode === 'publicId' ? 'Enter a complete UniMateLK ID.' : 'Enter at least three characters.',
          404: 'No available profile matches that UniMateLK ID.',
          429: 'Too many searches. Wait a minute and try again.',
        }[error.status] : null
        setResult({ query, error: message || 'The search could not be completed. Try again.' })
      },
    )
    return () => controller.abort()
  }, [query])

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    setQuery({ mode, value: value.trim(), page: 0 })
  }

  const data = completed?.data
  return <section className="gallery-results gallery-directory" aria-labelledby="find-friends-heading">
    <h2 id="find-friends-heading">Search student profiles</h2>
    <form className="gallery-directory-form" onSubmit={submit}>
      <label>Search by
        <select value={mode} onChange={event => {
          setMode(event.target.value === 'publicId' ? 'publicId' : 'keyword')
          setValue('')
          setQuery(null)
        }}>
          <option value="keyword">Name or keyword</option>
          <option value="publicId">UniMateLK ID</option>
        </select>
      </label>
      <label>{mode === 'publicId' ? 'UniMateLK ID' : 'Name or keyword'}
        <input required value={value} maxLength={mode === 'publicId' ? 32 : 100}
          minLength={mode === 'keyword' ? 3 : undefined} autoComplete="off" spellCheck={false}
          placeholder={mode === 'publicId' ? 'ULK-XXXX-XXXX-XXXX-XXXX-XXXX' : 'Name, campus, degree or bio'}
          onChange={event => setValue(event.target.value)} />
      </label>
      <Button type="submit" disabled={loading || value.trim().length < (mode === 'keyword' ? 3 : 1)}>Search</Button>
    </form>
    <div aria-busy={loading}>
      {loading && <p role="status">Searching student profiles…</p>}
      {completed?.error && <StatusBanner kind="danger">{completed.error}</StatusBanner>}
      {data && data.items.length === 0 && <p role="status">No matching student profiles found.</p>}
      {!!data?.items.length && <ul className="gallery-directory-list" aria-label="Student profiles">
        {data.items.map(person => {
          const portrait = safeAvatarUrl(person.profilePhotoPath)
          return <li key={person.userId}>
            {portrait && <img src={portrait} alt="" loading="lazy" />}
            <div><strong>{person.name}</strong>
              {(person.degree || person.campus) && <p>{[person.degree, person.campus].filter(Boolean).join(' · ')}</p>}
            </div>
            <Link to={`/people/${person.userId}`} aria-label={`Open profile for ${person.name}`}>Open profile</Link>
          </li>
        })}
      </ul>}
      {query && data && (data.page > 0 || data.hasNext) && <nav className="gallery-directory-pages" aria-label="Student profile pages">
        <Button kind="secondary" disabled={data.page === 0} onClick={() => setQuery({ ...query, page: data.page - 1 })}>Previous</Button>
        <span>Page {data.page + 1}</span>
        <Button kind="secondary" disabled={!data.hasNext} onClick={() => setQuery({ ...query, page: data.page + 1 })}>Next</Button>
      </nav>}
    </div>
  </section>
}
