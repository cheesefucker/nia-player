import { useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { api } from '../api'
import type { SearchResult } from '../api'
import { AlbumGrid } from './AlbumCard'
import { ArtistArt } from './ArtistArt'
import { RemoteSearch } from './RemoteSearch'
import { TrackList } from './TrackList'
import { YtmSearchResults } from './YtmSearchResults'
import { t } from '../i18n'

export type SearchTab = 'library' | 'ytm' | 'soulseek'

export function SearchResults({ query, tab, onTab }: { query: string; tab: SearchTab; onTab: (tab: SearchTab) => void }) {
  const [result, setResult] = useState<SearchResult | null>(null)

  useEffect(() => {
    if (!query || tab !== 'library') {
      return
    }
    let cancelled = false
    const timer = window.setTimeout(() => {
      api
        .search(query)
        .then((data) => {
          if (!cancelled) {
            setResult(data)
          }
        })
        .catch(() => {
          if (!cancelled) {
            setResult(null)
          }
        })
    }, 200)
    return () => {
      cancelled = true
      window.clearTimeout(timer)
    }
  }, [query, tab])

  if (tab === 'ytm') {
    return <YtmSearchResults query={query} />
  }

  if (tab === 'soulseek') {
    return <RemoteSearch query={query} />
  }

  const empty = result && !result.artists.length && !result.albums.length && !result.tracks.length

  return (
    <div className="search-results">
      {empty && <p className="muted">{t('В библиотеке ничего нет — можно поискать в YouTube Music или скачать ниже.')}</p>}

      {result && result.artists.length > 0 && (
        <section>
          <h2>{t('Артисты')}</h2>
          <div className="shelf">
            {result.artists.map((artist) => (
              <Link key={artist.id} to={`/artists/${artist.id}`} className="album-card shelf__item">
                <div className="album-card__art">
                  <ArtistArt id={artist.id} name={artist.name} hasPhoto={artist.has_photo} coverAlbumId={artist.cover_album_id} coverVersion={artist.cover_v} />
                </div>
                <div className="album-card__title">{artist.name}</div>
              </Link>
            ))}
          </div>
        </section>
      )}

      {result && result.tracks.length > 0 && (
        <section>
          <h2>{t('Треки')}</h2>
          <TrackList tracks={result.tracks} showAlbum showCover />
        </section>
      )}

      {result && result.albums.length > 0 && (
        <section>
          <h2>{t('Альбомы')}</h2>
          <AlbumGrid albums={result.albums} />
        </section>
      )}

      {query.length >= 3 && (
        <p className="muted small ytm-hint">
          {t('Нет нужного? ')}
          <button className="link-button" onClick={() => onTab('ytm')}>
            {t('Поищи в YouTube Music')}
          </button>{' '}
          {t(' — там вся дискография артистов.')}
        </p>
      )}
    </div>
  )
}
