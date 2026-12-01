import { useParams } from 'react-router-dom'
import { api, coverUrl } from '../api'
import type { Track } from '../api'
import { AlbumGrid } from '../components/AlbumCard'
import { ArtistMosaic } from '../components/ArtistMosaic'
import { Icon } from '../components/Icon'
import { usePlayer } from '../player/PlayerContext'
import { useCombinedCenters } from '../artistPalette'
import { COVER_SEPARATOR, THEME_PRIORITY, useCoverTheme } from '../coverTheme'
import { useFetch } from '../useFetch'

export function ArtistPage() {
  const { id = '' } = useParams()
  const { playTracks } = usePlayer()
  const artist = useFetch(() => api.artist(id), [id])
  const own = artist.data ? artist.data.albums.filter((a) => a.has_cover) : []
  const source = own.length > 0 ? own : artist.data ? artist.data.appears_on.filter((a) => a.has_cover) : []
  const covers = source.map((a) => coverUrl(a.id, a.cover_v)).filter((url): url is string => url !== null)
  useCoverTheme(covers.length > 0 ? covers.join(COVER_SEPARATOR) : null, THEME_PRIORITY.page)
  const centers = useCombinedCenters(covers)

  if (!artist.data) {
    return <div className="page" />
  }
  const data = artist.data

  const playAll = async (shuffle: boolean) => {
    const tracks: Track[] = await api.artistTracks(data.id)
    playTracks(shuffle ? [...tracks].sort(() => Math.random() - 0.5) : tracks)
  }

  return (
    <div className="page cover-theme">
      <ArtistMosaic covers={covers} centers={centers} />
      <header className="detail-header artist-header">
        <div className="detail-header__meta">
          <span className="eyebrow">Артист</span>
          <h1>{data.name}</h1>
          <p>
            {data.albums.length} альб.{data.appears_on.length > 0 ? ` · участвует ещё в ${data.appears_on.length}` : ''}
          </p>
          <div className="actions">
            <button className="button button--accent" onClick={() => playAll(false)}>
              <Icon name="play" /> Играть всё
            </button>
            <button className="button" onClick={() => playAll(true)}>
              <Icon name="shuffle" /> Вперемешку
            </button>
          </div>
        </div>
      </header>
      {data.albums.length > 0 && (
        <>
          <h2>Альбомы</h2>
          <AlbumGrid albums={data.albums} />
        </>
      )}
      {data.appears_on.length > 0 && (
        <>
          <h2>Участвует в</h2>
          <AlbumGrid albums={data.appears_on} />
        </>
      )}
    </div>
  )
}
