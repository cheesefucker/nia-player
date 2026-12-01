import { useEffect, useMemo, useRef, useState } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { api, coverUrl, formatLongDuration } from '../api'
import type { Album } from '../api'
import { AlbumCard } from '../components/AlbumCard'
import { ArtistMosaic } from '../components/ArtistMosaic'
import { Cover } from '../components/Cover'
import { Icon } from '../components/Icon'
import { SearchResults } from '../components/SearchResults'
import type { SearchTab } from '../components/SearchResults'
import { usePlayer } from '../player/PlayerContext'
import { useFetch } from '../useFetch'

const SHELF_SIZE = 16
const RANDOM_SIZE = 14

export function HomePage() {
  const { playTracks } = usePlayer()
  const [params, setParams] = useSearchParams()
  const [query, setQuery] = useState(params.get('q') ?? '')
  const [tab, setTab] = useState<SearchTab>(params.get('tab') === 'ytm' ? 'ytm' : 'library')
  const inputRef = useRef<HTMLInputElement>(null)
  const stats = useFetch(api.stats, [])
  const albums = useFetch(() => api.albums('added', 5000), [])
  const artists = useFetch(api.artists, [])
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

  const recent = (albums.data ?? []).slice(0, SHELF_SIZE)
  const random = useMemo(() => pickRandom(albums.data ?? [], RANDOM_SIZE), [albums.data])
  const topArtists = useMemo(
    () => [...(artists.data ?? [])].sort((a, b) => (b.album_count ?? 0) - (a.album_count ?? 0)).slice(0, SHELF_SIZE),
    [artists.data],
  )
  const mosaic = recent
    .filter((album) => album.has_cover)
    .map((album) => coverUrl(album.id, album.cover_v))
    .filter((url): url is string => url !== null)

  const playRandom = async () => {
    playTracks(await api.randomTracks(100))
  }

  return (
    <div className="page home">
      <ArtistMosaic covers={mosaic} />
      <section className={`home-hero ${trimmed ? 'home-hero--compact' : ''}`}>
        {!trimmed && <h1 className="home-hero__title">Что послушаем?</h1>}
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
            <button className="button button--accent button--large" onClick={playRandom}>
              <Icon name="dice" /> Случайный микс
            </button>
          </div>
        )}
      </section>

      {trimmed ? (
        <SearchResults query={trimmed} tab={tab} onTab={setTab} />
      ) : (
        <>
          {recent.length > 0 && <Shelf title="Недавно добавленные" link="/albums" albums={recent} />}
          {random.length > 0 && <Shelf title="Наугад из библиотеки" albums={random} />}
          {topArtists.length > 0 && (
            <section className="home-shelf">
              <div className="section-header">
                <h2>Артисты</h2>
                <Link to="/artists" className="muted small">
                  все →
                </Link>
              </div>
              <div className="shelf">
                {topArtists.map((artist) => (
                  <Link key={artist.id} to={`/artists/${artist.id}`} className="album-card shelf__item">
                    <div className="album-card__art">
                      <Cover albumId={artist.cover_album_id} version={artist.cover_v} hasCover={!!artist.cover_album_id} title={artist.name} />
                    </div>
                    <div className="album-card__title">{artist.name}</div>
                    <div className="album-card__sub">{artist.album_count} альб.</div>
                  </Link>
                ))}
              </div>
            </section>
          )}
          {albums.data?.length === 0 && (
            <p className="muted">
              Библиотека пустая. Проверь папку с музыкой в <Link to="/settings">настройках</Link>.
            </p>
          )}
        </>
      )}
    </div>
  )
}

function Shelf({ title, albums, link }: { title: string; albums: Album[]; link?: string }) {
  return (
    <section className="home-shelf">
      <div className="section-header">
        <h2>{title}</h2>
        {link && (
          <Link to={link} className="muted small">
            все →
          </Link>
        )}
      </div>
      <div className="shelf">
        {albums.map((album) => (
          <div key={album.id} className="shelf__item">
            <AlbumCard album={album} />
          </div>
        ))}
      </div>
    </section>
  )
}

function pickRandom(albums: Album[], count: number): Album[] {
  const pool = [...albums]
  const picked: Album[] = []
  while (pool.length > 0 && picked.length < count) {
    picked.push(pool.splice(Math.floor(Math.random() * pool.length), 1)[0])
  }
  return picked
}
