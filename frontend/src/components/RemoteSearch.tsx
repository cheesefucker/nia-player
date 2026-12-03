import { useEffect, useRef, useState } from 'react'
import { Link } from 'react-router-dom'
import { api, formatBytes, formatLongDuration } from '../api'
import type { SoulseekCandidate, SoulseekSearch } from '../api'
import { Icon } from './Icon'

const RUTRACKER_SEARCH = 'https://rutracker.org/forum/tracker.php?nm='
const POLL_MS = 1500
const MAX_POLLS = 25
const SEARCH_DELAY_MS = 900
const MIN_QUERY = 3

function quality(candidate: SoulseekCandidate): string {
  const format = candidate.format.toUpperCase()
  if (candidate.bit_depth && candidate.sample_rate) {
    return `${format} ${candidate.bit_depth}/${(candidate.sample_rate / 1000).toFixed(1)}`
  }
  if (candidate.bitrate) {
    return `${format} ${candidate.bitrate}`
  }
  return format
}

export function RemoteSearch({ query }: { query: string }) {
  const [search, setSearch] = useState<SoulseekSearch | null>(null)
  const [running, setRunning] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [queued, setQueued] = useState<Set<string>>(new Set())
  const [expanded, setExpanded] = useState<string | null>(null)
  const timer = useRef(0)

  useEffect(() => () => window.clearTimeout(timer.current), [])

  const start = async (query: string) => {
    window.clearTimeout(timer.current)
    setError(null)
    setRunning(true)
    setSearch(null)
    try {
      const { id } = await api.soulseekSearch(query)
      let polls = 0
      const poll = async () => {
        polls++
        try {
          const result = await api.soulseekResults(id)
          setSearch(result)
          if (result.complete || polls >= MAX_POLLS) {
            setRunning(false)
            return
          }
        } catch (e) {
          setError((e as Error).message)
          setRunning(false)
          return
        }
        timer.current = window.setTimeout(poll, POLL_MS)
      }
      timer.current = window.setTimeout(poll, POLL_MS)
    } catch (e) {
      setError((e as Error).message)
      setRunning(false)
    }
  }

  const download = async (candidate: SoulseekCandidate) => {
    const key = `${candidate.username}|${candidate.directory}`
    try {
      await api.soulseekDownload(candidate)
      setQueued((prev) => new Set(prev).add(key))
    } catch (e) {
      setError((e as Error).message)
    }
  }

  useEffect(() => {
    window.clearTimeout(timer.current)
    setSearch(null)
    setRunning(false)
    setError(null)
    if (query.length < MIN_QUERY) {
      return
    }
    timer.current = window.setTimeout(() => {
      start(query)
    }, SEARCH_DELAY_MS)
  }, [query])

  return (
    <section className="remote-search">
      {error && <p className="notice notice--error">{error}</p>}

      <p className="muted small">
        {query.length < MIN_QUERY
          ? 'Введи артиста и альбом — ищу папки у пользователей Soulseek.'
          : search
            ? `${search.complete ? 'Нашлось' : 'Ищу… нашлось'} ${search.results.length} папок · ответили ${search.response_count}`
            : running || !error
              ? 'Ищу в Soulseek…'
              : ''}
      </p>

      <div className="candidate-list">
        {search?.results.map((candidate) => {
          const key = `${candidate.username}|${candidate.directory}`
          const isQueued = queued.has(key)
          return (
            <div key={key} className="candidate">
              <div className="candidate__main" onClick={() => setExpanded(expanded === key ? null : key)}>
                <div className="candidate__title">{candidate.name}</div>
                <div className="candidate__sub">
                  {candidate.parent && <span>{candidate.parent} · </span>}
                  {candidate.track_count} тр. · {formatBytes(candidate.size)}
                  {candidate.duration > 0 && ` · ${formatLongDuration(candidate.duration)}`}
                </div>
                <div className="candidate__tags">
                  <span className={`tag ${['flac', 'wav', 'ape', 'wv', 'alac', 'aiff'].includes(candidate.format) ? 'tag--accent' : ''}`}>
                    {quality(candidate)}
                  </span>
                  {candidate.in_library && <span className="tag tag--accent">уже в библиотеке</span>}
                  <span className={`tag ${candidate.free_slot ? '' : 'tag--dim'}`}>
                    {candidate.free_slot ? 'слот свободен' : `очередь ${candidate.queue_length}`}
                  </span>
                  <span className="tag tag--dim">{formatBytes(candidate.upload_speed)}/с</span>
                  <span className="tag tag--dim">{candidate.username}</span>
                </div>
                {expanded === key && (
                  <ol className="candidate__tracks">
                    {candidate.tracks.map((track) => (
                      <li key={track}>{track}</li>
                    ))}
                  </ol>
                )}
              </div>
              <button className={`button ${isQueued ? '' : 'button--accent'}`} disabled={isQueued} onClick={() => download(candidate)}>
                {isQueued ? <><Icon name="check" /> В загрузках</> : <><Icon name="download" /> Скачать</>}
              </button>
            </div>
          )
        })}
      </div>
      <p className="muted small">
        Нет в Soulseek?{' '}
        <a href={RUTRACKER_SEARCH + encodeURIComponent(query)} target="_blank" rel="noreferrer">
          Поищи на RuTracker ↗
        </a>{' '}
        и вставь magnet-ссылку в <Link to="/downloads">Загрузках</Link>.
      </p>
    </section>
  )
}
