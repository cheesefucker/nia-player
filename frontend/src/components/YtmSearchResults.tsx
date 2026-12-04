import { useEffect, useState } from 'react'
import { api } from '../api'
import type { YtmSearch } from '../api'
import { TrackList } from './TrackList'
import { YtmAlbumGrid, YtmArtistRow } from './Ytm'
import { t } from '../i18n'

export function YtmSearchResults({ query }: { query: string }) {
  const [result, setResult] = useState<YtmSearch | null>(null)
  const [loading, setLoading] = useState(false)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    if (query.length < 2) {
      setResult(null)
      return
    }
    let cancelled = false
    const timer = window.setTimeout(async () => {
      setLoading(true)
      setError(null)
      try {
        const data = await api.ytmSearch(query)
        if (!cancelled) {
          setResult(data)
        }
      } catch (e) {
        if (!cancelled) {
          setError((e as Error).message)
        }
      } finally {
        if (!cancelled) {
          setLoading(false)
        }
      }
    }, 500)
    return () => {
      cancelled = true
      window.clearTimeout(timer)
    }
  }, [query])

  if (error) {
    return <p className="notice notice--error">{error}</p>
  }
  if (!result) {
    return <p className="muted">{loading ? t('Ищу в YouTube Music…') : t('Введи артиста, альбом или трек.')}</p>
  }

  return (
    <div className={loading ? 'is-loading' : ''}>
      {result.artists.length > 0 && (
        <section>
          <h2>{t('Артисты')}</h2>
          <YtmArtistRow artists={result.artists} />
        </section>
      )}
      {result.albums.length > 0 && (
        <section>
          <h2>{t('Альбомы и синглы')}</h2>
          <YtmAlbumGrid albums={result.albums} />
        </section>
      )}
      {result.songs.length > 0 && (
        <section>
          <h2>{t('Треки')}</h2>
          <TrackList tracks={result.songs} showAlbum showCover />
        </section>
      )}
    </div>
  )
}
