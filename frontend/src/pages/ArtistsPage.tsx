import { useMemo, useState } from 'react'
import { Link } from 'react-router-dom'
import { api, coverUrl } from '../api'
import { popDelay } from '../popDelay'
import { ArtistMosaic } from '../components/ArtistMosaic'
import { ArtistArt } from '../components/ArtistArt'
import { markTouched } from '../touched'
import { useFetch } from '../useFetch'
import { t, tf } from '../i18n'

export function ArtistsPage() {
  const artists = useFetch(api.artists, [])
  const [filter, setFilter] = useState('')
  const mosaic = useMemo(
    () =>
      (artists.data ?? [])
        .filter((a) => a.cover_album_id)
        .slice(0, 16)
        .map((a) => coverUrl(a.cover_album_id, a.cover_v))
        .filter((url): url is string => url !== null),
    [artists.data],
  )

  const visible = useMemo(() => {
    const query = filter.trim().toLowerCase()
    return (artists.data ?? []).filter((a) => !query || a.name.toLowerCase().includes(query))
  }, [artists.data, filter])

  return (
    <div className="page mosaic-page">
      <ArtistMosaic covers={mosaic} />
      <div className="section-header">
        <h1>
          {t('Артисты')} {artists.data && <span className="count">{visible.length}</span>}
        </h1>
        <input className="input input--small" placeholder={t('Фильтр')} value={filter} onChange={(e) => setFilter(e.target.value)} />
      </div>
      <div className="album-grid album-grid--pop">
        {visible.map((artist) => (
          <Link key={artist.id} to={`/artists/${artist.id}`} className="album-card" style={popDelay()} onMouseEnter={markTouched}>
            <div className="album-card__art">
              <ArtistArt id={artist.id} name={artist.name} hasPhoto={artist.has_photo} coverAlbumId={artist.cover_album_id} coverVersion={artist.cover_v} stylized />
            </div>
            <div className="album-card__title">{artist.name}</div>
            <div className="album-card__sub">{tf('{} альб.', artist.album_count)}</div>
          </Link>
        ))}
      </div>
    </div>
  )
}
