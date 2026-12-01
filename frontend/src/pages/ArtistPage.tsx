import { useParams } from 'react-router-dom'
import { api, coverUrl } from '../api'
import type { Track } from '../api'
import { AlbumGrid } from '../components/AlbumCard'
import { Backdrop } from '../components/Backdrop'
import { Cover } from '../components/Cover'
import { Icon } from '../components/Icon'
import { usePlayer } from '../player/PlayerContext'
import { useCoverPalette } from '../useCoverPalette'
import { useFetch } from '../useFetch'

export function ArtistPage() {
  const { id = '' } = useParams()
  const { playTracks } = usePlayer()
  const artist = useFetch(() => api.artist(id), [id])
  const coverAlbum = artist.data ? artist.data.albums.find((a) => a.has_cover) ?? artist.data.appears_on.find((a) => a.has_cover) : undefined
  const backdrop = coverAlbum ? coverUrl(coverAlbum.id, coverAlbum.cover_v) : null
  const palette = useCoverPalette(backdrop)

  if (!artist.data) {
    return <div className="page" />
  }
  const data = artist.data

  const playAll = async (shuffle: boolean) => {
    const tracks: Track[] = await api.artistTracks(data.id)
    playTracks(shuffle ? [...tracks].sort(() => Math.random() - 0.5) : tracks)
  }

  return (
    <div className={`page cover-theme ${palette ? 'is-ready' : ''}`}>
      <Backdrop src={backdrop} className="page-backdrop" />
      <header className="detail-header">
        <Cover albumId={coverAlbum?.id} version={coverAlbum?.cover_v} hasCover={!!coverAlbum} title={data.name} className="detail-header__cover detail-header__cover--round" />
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
