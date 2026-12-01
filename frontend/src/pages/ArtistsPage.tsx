import { useMemo, useState } from 'react'
import { Link } from 'react-router-dom'
import { api, coverUrl } from '../api'
import { popDelay } from '../popDelay'
import { ArtistMosaic } from '../components/ArtistMosaic'
import { Cover } from '../components/Cover'
import { MiniCover } from '../components/MiniCover'
import { markTouched } from '../touched'
import { useFetch } from '../useFetch'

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
          Артисты {artists.data && <span className="count">{visible.length}</span>}
        </h1>
        <input className="input input--small" placeholder="Фильтр" value={filter} onChange={(e) => setFilter(e.target.value)} />
      </div>
      <div className="album-grid album-grid--pop">
        {visible.map((artist) => (
          <Link key={artist.id} to={`/artists/${artist.id}`} className="album-card" style={popDelay()} onMouseEnter={markTouched}>
            <div className="album-card__art">
              <Cover albumId={artist.cover_album_id} version={artist.cover_v} hasCover={!!artist.cover_album_id} title={artist.name} />
              <MiniCover src={artist.cover_album_id ? coverUrl(artist.cover_album_id, artist.cover_v) : null} native />
            </div>
            <div className="album-card__title">{artist.name}</div>
            <div className="album-card__sub">{artist.album_count} альб.</div>
          </Link>
        ))}
      </div>
    </div>
  )
}
