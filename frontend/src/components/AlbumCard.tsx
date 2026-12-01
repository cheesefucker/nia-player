import { Link } from 'react-router-dom'
import { api, coverUrl } from '../api'
import type { Album } from '../api'
import { useRemappedCover } from '../coverRemap'
import { usePlayer } from '../player/PlayerContext'
import { Cover } from './Cover'
import { Icon } from './Icon'

export function AlbumCard({ album, showArtist = true }: { album: Album; showArtist?: boolean }) {
  const { playTracks } = usePlayer()
  const remapped = useRemappedCover(album.has_cover ? coverUrl(album.id, album.cover_v) : null)

  const play = async (event: React.MouseEvent) => {
    event.preventDefault()
    const details = await api.album(album.id)
    playTracks(details.tracks)
  }

  return (
    <Link to={`/albums/${album.id}`} className="album-card">
      <div className="album-card__art">
        <Cover albumId={album.id} version={album.cover_v} hasCover={album.has_cover} title={album.title} />
        {remapped && <img className="cover album-card__remap" src={remapped} alt="" />}
        {(album.edition_count ?? 1) > 1 && <span className="album-card__badge">{album.edition_count} изд.</span>}
        <button className="album-card__play" onClick={play} aria-label="Играть">
          <Icon name="play" size={22} />
        </button>
      </div>
      <div className="album-card__title">{album.title}</div>
      <div className="album-card__sub">
        {showArtist ? album.artist : album.year ?? ''}
        {showArtist && album.year ? ` · ${album.year}` : ''}
      </div>
    </Link>
  )
}

interface AlbumGridProps {
  albums: Album[]
  showArtist?: boolean
  clamp?: boolean
}

export function AlbumGrid({ albums, showArtist = true, clamp = false }: AlbumGridProps) {
  return (
    <div className={`album-grid ${clamp ? 'album-grid--clamp' : ''}`}>
      {albums.map((album) => (
        <AlbumCard key={album.id} album={album} showArtist={showArtist} />
      ))}
    </div>
  )
}
