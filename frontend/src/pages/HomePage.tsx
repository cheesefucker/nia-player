import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { api, coverUrl, formatLongDuration } from '../api'
import type { Album } from '../api'
import { ArtistMosaic } from '../components/ArtistMosaic'
import { MiniCover } from '../components/MiniCover'
import { markTouched } from '../touched'
import { Cover } from '../components/Cover'
import { Icon } from '../components/Icon'
import { SearchResults } from '../components/SearchResults'
import type { SearchTab } from '../components/SearchResults'
import { readHistory } from '../history'
import { usePlayer } from '../player/PlayerContext'
import { useFetch } from '../useFetch'
import { t, tf, tn } from '../i18n'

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
  played: t('слушал'),
  related: t('похожее'),
  random: '',
}

interface GridSize {
  columns: number
  rows: number
  height: number
}

interface Placement {
  column: number
  row: number
  width: number
  height: number
  delay: number
}

type TileKind = 'big' | 'wide' | 'tall' | 'small'

const SHAPES: [number, number, number][] = [
  [2, 2, 0.08],
  [2, 1, 0.12],
  [1, 2, 0.12],
  [1, 1, 0.68],
]

const SEARCH_TABS: SearchTab[] = ['library', 'ytm', 'soulseek']

export function HomePage() {
  const { playTracks } = usePlayer()
  const [params, setParams] = useSearchParams()
  const [query, setQuery] = useState(params.get('q') ?? '')
  const [tab, setTab] = useState<SearchTab>(SEARCH_TABS.includes(params.get('tab') as SearchTab) ? (params.get('tab') as SearchTab) : 'library')
  const inputRef = useRef<HTMLInputElement>(null)
  const stats = useFetch(api.stats, [])
  const albums = useFetch(() => api.albums('added', 5000), [])
  const trimmed = query.trim()

  useEffect(() => {
    const timer = window.setTimeout(() => {
      setParams((params) => {
        params.delete('q')
        params.delete('tab')
        if (trimmed) {
          params.set('q', trimmed)
        }
        if (tab !== 'library') {
          params.set('tab', tab)
        }
        return params
      }, { replace: true })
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
            placeholder={t('артист, альбом или трек')}
            value={query}
            onChange={(event) => setQuery(event.target.value)}
            onKeyDown={(event) => {
              if (event.key === 'Escape') {
                setQuery('')
              }
            }}
          />
          {query && (
            <button className="home-search__clear" onClick={() => setQuery('')} aria-label={t('Очистить')}>
              ×
            </button>
          )}
          <span className="home-search__tabs">
            <button className={tab === 'library' ? 'is-active' : ''} onClick={() => setTab('library')}>
              {t('Библиотека')}
            </button>
            <button className={tab === 'ytm' ? 'is-active' : ''} onClick={() => setTab('ytm')}>
              YouTube
            </button>
            <button className={tab === 'soulseek' ? 'is-active' : ''} onClick={() => setTab('soulseek')}>
              Soulseek
            </button>
          </span>
        </label>
        {!trimmed && (
          <div className="home-hero__footer">
            {stats.data && (
              <span className="home-stats">
                <b>{stats.data.artists}</b> {tn('артистов', stats.data.artists)} · <b>{stats.data.albums}</b> {tn('альбомов', stats.data.albums)} · <b>{stats.data.tracks}</b> {tn('треков', stats.data.tracks)} ·{' '}
                <b>{formatLongDuration(stats.data.duration)}</b> · <b>{(stats.data.size / 1024 ** 3).toFixed(1)}</b> {t('ГБ')}
              </span>
            )}
            <button className="home-random" onClick={playRandom}>
              <Icon name="dice" size={18} /> {t('микс')}
            </button>
          </div>
        )}
      </section>

      {trimmed ? <SearchResults query={trimmed} tab={tab} onTab={setTab} /> : <TileWall picks={picks} />}

      {!trimmed && albums.data?.length === 0 && (
        <p className="muted">
          {t('Библиотека пустая. Проверь папку с музыкой в ')}<Link to="/settings">{t('настройках')}</Link>.
        </p>
      )}
    </div>
  )
}

function TileWall({ picks }: { picks: Pick[] }) {
  const { playTracks } = usePlayer()
  const wallRef = useRef<HTMLDivElement>(null)
  const [size, setSize] = useState<GridSize | null>(null)
  const [seed] = useState(() => Math.floor(Math.random() * 2 ** 31))

  useLayoutEffect(() => {
    const wall = wallRef.current
    if (!wall) {
      return
    }
    const measure = () => {
      const rect = wall.getBoundingClientRect()
      const width = rect.width
      const height = Math.max(0, visibleBottom() - rect.top - BOTTOM_SPACE)
      const target = window.innerWidth <= 760 ? MOBILE_TARGET_TILE : TARGET_TILE
      const columns = Math.max(3, Math.round((width + GAP) / (target + GAP)))
      const cell = (width - GAP * (columns - 1)) / columns
      const rows = Math.max(2, Math.round((height + GAP) / (cell + GAP)))
      setSize((previous) =>
        previous && previous.columns === columns && previous.rows === rows && Math.abs(previous.height - height) < 1 ? previous : { columns, rows, height },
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

  const placements = useMemo(() => (size ? pack(size.columns, size.rows, seed) : []), [size, seed])
  const items = placements.slice(0, picks.length).map((placement, index) => ({ placement, pick: picks[index] }))

  const play = async (event: React.MouseEvent, album: Album) => {
    event.preventDefault()
    const details = await api.album(album.id)
    playTracks(details.tracks)
  }

  return (
    <div
      ref={wallRef}
      className="tile-wall"
      style={
        size
          ? { gridTemplateColumns: `repeat(${size.columns}, 1fr)`, gridTemplateRows: `repeat(${size.rows}, 1fr)`, height: `${size.height}px`, gap: `${GAP}px` }
          : undefined
      }
    >
      {items.map(({ placement, pick: { album, reason } }) => {
        const kind = tileKind(placement)
        return (
          <Link
            key={album.id}
            to={`/albums/${album.id}`}
            className={`tile tile--${kind}`}
            onMouseEnter={markTouched}
            style={{
              gridColumn: `${placement.column + 1} / span ${placement.width}`,
              gridRow: `${placement.row + 1} / span ${placement.height}`,
              animationDelay: `${placement.delay}ms`,
            }}
          >
            <span className="tile__art">
              <Cover albumId={album.id} version={album.cover_v} hasCover={album.has_cover} title={album.title} />
              <MiniCover src={album.has_cover ? coverUrl(album.id, album.cover_v) : null} native />
            </span>
            {reason !== 'random' && <span className="tile__badge">{REASON_LABELS[reason]}</span>}
            <span className="tile__info">
              <span className="tile__title">{album.title}</span>
              <span className="tile__artist">{album.artist}</span>
              {(kind === 'wide' || kind === 'tall' || kind === 'big') && (
                <span className="tile__meta">
                  {[album.year, tf('{} тр.', album.track_count), formatLongDuration(album.duration)].filter(Boolean).join(' · ')}
                </span>
              )}
            </span>
            <button className="tile__play" onClick={(event) => play(event, album)} aria-label={t('Играть')}>
              <Icon name="play" size={kind === 'big' ? 26 : 18} />
            </button>
          </Link>
        )
      })}
    </div>
  )
}

function tileKind(placement: Placement): TileKind {
  if (placement.width > 1 && placement.height > 1) {
    return 'big'
  }
  if (placement.width > 1) {
    return 'wide'
  }
  if (placement.height > 1) {
    return 'tall'
  }
  return 'small'
}

function pack(columns: number, rows: number, seed: number): Placement[] {
  const random = mulberry32(seed)
  const taken = Array.from({ length: rows }, () => new Array<boolean>(columns).fill(false))
  const fits = (column: number, row: number, width: number, height: number) => {
    if (column + width > columns || row + height > rows) {
      return false
    }
    for (let y = row; y < row + height; y++) {
      for (let x = column; x < column + width; x++) {
        if (taken[y][x]) {
          return false
        }
      }
    }
    return true
  }
  const placements: Placement[] = []
  const heroSize = columns >= 8 && rows >= 4 ? 3 : 2
  for (let row = 0; row < rows; row++) {
    for (let column = 0; column < columns; column++) {
      if (taken[row][column]) {
        continue
      }
      let chosen: [number, number] = [1, 1]
      if (placements.length === 0 && rows >= heroSize && fits(column, row, heroSize, heroSize)) {
        chosen = [heroSize, heroSize]
      } else {
        const roll = random()
        let accumulated = 0
        const shape = SHAPES.find(([, , weight]) => {
          accumulated += weight
          return roll < accumulated
        })
        if (shape && fits(column, row, shape[0], shape[1])) {
          chosen = [shape[0], shape[1]]
        }
      }
      const [width, height] = chosen
      for (let y = row; y < row + height; y++) {
        for (let x = column; x < column + width; x++) {
          taken[y][x] = true
        }
      }
      placements.push({ column, row, width, height, delay: Math.round(random() * 600) })
    }
  }
  return placements
}

function mulberry32(seed: number): () => number {
  let state = seed
  return () => {
    state = (state + 0x6d2b79f5) | 0
    let t = Math.imul(state ^ (state >>> 15), 1 | state)
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296
  }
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
