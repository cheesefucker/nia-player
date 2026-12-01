import { useEffect, useState } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { api } from '../api'
import type { SearchResult } from '../api'
import { AlbumGrid } from '../components/AlbumCard'
import { Cover } from '../components/Cover'
import { RemoteSearch } from '../components/RemoteSearch'
import { YtmSearchResults } from '../components/YtmSearchResults'
import { TrackList } from '../components/TrackList'

export function SearchPage() {
  const [params, setParams] = useSearchParams()
  const [query, setQuery] = useState(params.get('q') ?? '')
  const [tab, setTab] = useState<'library' | 'ytm'>(params.get('tab') === 'ytm' ? 'ytm' : 'library')
  const [result, setResult] = useState<SearchResult | null>(null)

  useEffect(() => {
    const trimmed = query.trim()
    const timer = window.setTimeout(() => {
      const next: Record<string, string> = {}
      if (trimmed) {
        next.q = trimmed
      }
      if (tab === 'ytm') {
        next.tab = 'ytm'
      }
      setParams(next, { replace: true })
      if (!trimmed || tab === 'ytm') {
        setResult(null)
        return
      }
      api.search(trimmed).then(setResult).catch(() => setResult(null))
    }, 200)
    return () => window.clearTimeout(timer)
  }, [query, tab, setParams])

  const empty = result && !result.artists.length && !result.albums.length && !result.tracks.length

  return (
    <div className="page">
      <input
        className="input input--search"
        autoFocus
        placeholder="Артист, альбом или трек"
        value={query}
        onChange={(e) => setQuery(e.target.value)}
      />

      <div className="chips search-tabs">
        <button className={`chip ${tab === 'library' ? 'chip--active' : ''}`} onClick={() => setTab('library')}>
          Моя библиотека
        </button>
        <button className={`chip ${tab === 'ytm' ? 'chip--active' : ''}`} onClick={() => setTab('ytm')}>
          YouTube Music
        </button>
      </div>

      {tab === 'ytm' && <YtmSearchResults query={query.trim()} />}

      {tab === 'library' && empty && <p className="muted">В библиотеке ничего нет — можно скачать ниже.</p>}

      {tab === 'library' && result && result.artists.length > 0 && (
        <section>
          <h2>Артисты</h2>
          <div className="artist-row">
            {result.artists.map((artist) => (
              <Link key={artist.id} to={`/artists/${artist.id}`} className="artist-card">
                <Cover albumId={artist.cover_album_id} version={artist.cover_v} hasCover={!!artist.cover_album_id} title={artist.name} className="artist-card__image" />
                <div className="artist-card__name">{artist.name}</div>
              </Link>
            ))}
          </div>
        </section>
      )}

      {tab === 'library' && result && result.tracks.length > 0 && (
        <section>
          <h2>Треки</h2>
          <TrackList tracks={result.tracks} showAlbum showCover />
        </section>
      )}

      {tab === 'library' && result && result.albums.length > 0 && (
        <section>
          <h2>Альбомы</h2>
          <AlbumGrid albums={result.albums} />
        </section>
      )}

      {tab === 'library' && query.trim().length >= 3 && (
        <p className="muted small ytm-hint">
          Нет нужного?{' '}
          <button className="link-button" onClick={() => setTab('ytm')}>
            Поищи в YouTube Music
          </button>{' '}
          — там вся дискография артистов.
        </p>
      )}

      {tab === 'library' && query.trim().length >= 3 && <RemoteSearch query={query.trim()} />}
    </div>
  )
}
