import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { api, coverUrl, formatLongDuration } from '../api'
import type { Album } from '../api'
import { ArtistMosaic } from '../components/ArtistMosaic'
import { Cover } from '../components/Cover'
import { Icon } from '../components/Icon'
import { SearchResults } from '../components/SearchResults'
import type { SearchTab } from '../components/SearchResults'
import { readHistory } from '../history'
import { usePlayer } from '../player/PlayerContext'
import { useFetch } from '../useFetch'

const GAP = 12
const TARGET_TILE = 200
const MOBILE_TARGET_TILE = 120
const BOTTOM_SPACE = 16

type Reason = 'played' | 'related' | 'random'

interface Pick {
  album: Album
  reason: Reason
}

const REASON_LABELS: Record<Reason, string> = {
  played: 'слушал',
  related: 'похожее',
  random: '',
}

interface GridSize {
  columns: number
  rows: number
  tile: number
}

export function HomePage() {
  const { playTracks } = usePlayer()
  const [params, setParams] = useSearchParams()
  const [query, setQuery] = useState(params.get('q') ?? '')
  const [tab, setTab] = useState<SearchTab>(params.get('tab') === 'ytm' ? 'ytm' : 'library')
  const inputRef = useRef<HTMLInputElement>(null)
  const stats = useFetch(api.stats, [])
  const albums = useFetch(() => api.albums('added', 5000), [])
  const trimmed = query.trim()

  useEffect(() => {
    const timer = window.setTimeout(() => {
      const next: Record<string, string> = {}
      if (trimmed) {
        next.q = trimmed
      }
      if (tab === 'ytm') {
        next.tab = 'ytm'
      }
      setParams(next, { replace: true })
    }, 250)
    return () => window.clearTimeout(timer)
  }, [trimmed, tab, setParams])

  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      const target = event.target as HTMLElement
      if (event.key === '/' && target.tagName !== 'INPUT' && target.tagName !== 'TEXTAREA') {
        event.preventDefault()
        inputRef.current?.focus()
      }
    }
    window.addEventListener('keydown', onKey)
    return () => {
      window.removeEventListener('keydown', onKey)
    }
  }, [])

  const picks = useMemo(() => recommend(albums.data ?? []), [albums.data])
  const mosaic = (albums.data ?? [])
    .slice(0, 16)
    .filter((album) => album.has_cover)
    .map((album) => coverUrl(album.id, album.cover_v))
    .filter((url): url is string => url !== null)

  const playRandom = async () => {
    playTracks(await api.randomTracks(100))
  }

  return (
    <div className={`page home ${trimmed ? '' : 'home--fit'}`}>
      <ArtistMosaic covers={mosaic} />
      <section className="home-hero">
        <label className="home-search">
          <Icon name="search" size={22} />
          <input
            ref={inputRef}
            className="home-search__input"
            placeholder="артист, альбом или трек"
            value={query}
            onChange={(event) => setQuery(event.target.value)}
            onKeyDown={(event) => {
              if (event.key === 'Escape') {
                setQuery('')
              }
            }}
          />
          {query && (
            <button className="home-search__clear" onClick={() => setQuery('')} aria-label="Очистить">
              ×
            </button>
          )}
          <span className="home-search__tabs">
            <button className={tab === 'library' ? 'is-active' : ''} onClick={() => setTab('library')}>
              Библиотека
            </button>
            <button className={tab === 'ytm' ? 'is-active' : ''} onClick={() => setTab('ytm')}>
              YouTube
            </button>
          </span>
        </label>
        {!trimmed && (
          <div className="home-hero__footer">
            {stats.data && (
              <span className="home-stats">
                <b>{stats.data.artists}</b> артистов · <b>{stats.data.albums}</b> альбомов · <b>{stats.data.tracks}</b> треков ·{' '}
                <b>{formatLongDuration(stats.data.duration)}</b> · <b>{(stats.data.size / 1024 ** 3).toFixed(1)}</b> ГБ
              </span>
            )}
            <button className="home-random" onClick={playRandom}>
              <Icon name="dice" size={18} /> микс
            </button>
          </div>
        )}
      </section>

      {trimmed ? <SearchResults query={trimmed} tab={tab} onTab={setTab} /> : <TileWall picks={picks} />}

      {!trimmed && albums.data?.length === 0 && (
        <p className="muted">
          Библиотека пустая. Проверь папку с музыкой в <Link to="/settings">настройках</Link>.
        </p>
      )}
    </div>
  )
}

function TileWall({ picks }: { picks: Pick[] }) {
  const { playTracks } = usePlayer()
  const wallRef = useRef<HTMLDivElement>(null)
  const [size, setSize] = useState<GridSize | null>(null)

  useLayoutEffect(() => {
    const wall = wallRef.current
    if (!wall) {
      return
    }
    const measure = () => {
      const rect = wall.getBoundingClientRect()
      const bottom = visibleBottom()
      const width = rect.width
      const height = Math.max(0, bottom - rect.top - BOTTOM_SPACE)
      const target = window.innerWidth <= 760 ? MOBILE_TARGET_TILE : TARGET_TILE
      const columns = Math.max(2, Math.round((width + GAP) / (target + GAP)))
      const tile = (width - GAP * (columns - 1)) / columns
      const rows = Math.max(1, Math.floor((height + GAP) / (tile + GAP)))
      setSize((previous) =>
        previous && previous.columns === columns && previous.rows === rows && Math.abs(previous.tile - tile) < 0.5 ? previous : { columns, rows, tile },
      )
    }
    measure()
    const observer = new ResizeObserver(measure)
    observer.observe(wall)
    observer.observe(document.body)
    window.addEventListener('resize', measure)
    return () => {
      observer.disconnect()
      window.removeEventListener('resize', measure)
    }
  }, [])

  const featured = !!size && size.columns >= 4 && size.rows >= 2
  const visible = size ? picks.slice(0, size.columns * size.rows - (featured ? 3 : 0)) : []

  const play = async (event: React.MouseEvent, album: Album) => {
    event.preventDefault()
    const details = await api.album(album.id)
    playTracks(details.tracks)
  }

  return (
    <div
      ref={wallRef}
      className="tile-wall"
      style={size ? { gridTemplateColumns: `repeat(${size.columns}, 1fr)`, gridAutoRows: `${size.tile}px`, gap: `${GAP}px` } : undefined}
    >
      {visible.map(({ album, reason }, index) => (
        <Link
          key={album.id}
          to={`/albums/${album.id}`}
          className={`tile ${featured && index === 0 ? 'tile--featured' : ''}`}
          style={{ animationDelay: `${Math.min(index, 40) * 18}ms` }}
        >
          <Cover albumId={album.id} version={album.cover_v} hasCover={album.has_cover} title={album.title} />
          {reason !== 'random' && <span className="tile__badge">{REASON_LABELS[reason]}</span>}
          <span className="tile__info">
            <span className="tile__title">{album.title}</span>
            <span className="tile__artist">
              {album.artist}
              {album.year ? ` · ${album.year}` : ''}
            </span>
          </span>
          <button className="tile__play" onClick={(event) => play(event, album)} aria-label="Играть">
            <Icon name="play" size={featured && index === 0 ? 26 : 18} />
          </button>
        </Link>
      ))}
    </div>
  )
}

function visibleBottom(): number {
  let bottom = window.innerHeight
  const player = document.querySelector('.player-bar')
  if (player) {
    bottom = Math.min(bottom, player.getBoundingClientRect().top)
  }
  const sidebar = document.querySelector('.sidebar')
  if (sidebar) {
    const top = sidebar.getBoundingClientRect().top
    if (top > window.innerHeight / 2) {
      bottom = Math.min(bottom, top)
    }
  }
  return bottom
}

function recommend(albums: Album[]): Pick[] {
  const byId = new Map(albums.map((album) => [album.id, album]))
  const result: Pick[] = []
  const used = new Set<number>()
  const push = (album: Album | undefined, reason: Reason) => {
    if (album && !used.has(album.id)) {
      used.add(album.id)
      result.push({ album, reason })
    }
  }
  const played = readHistory()
    .map((id) => byId.get(id))
    .filter((album): album is Album => !!album)
  played.forEach((album) => push(album, 'played'))
  const artists = new Set(played.map((album) => album.artist_id))
  shuffle(albums.filter((album) => artists.has(album.artist_id))).forEach((album) => push(album, 'related'))
  shuffle(albums).forEach((album) => push(album, 'random'))
  return result
}

function shuffle<T>(items: T[]): T[] {
  const copy = [...items]
  for (let i = copy.length - 1; i > 0; i--) {
    const j = Math.floor(Math.random() * (i + 1))
    const swap = copy[i]
    copy[i] = copy[j]
    copy[j] = swap
  }
  return copy
}
