import { Link } from 'react-router-dom'
import { api, coverUrl } from '../api'
import type { Album } from '../api'
import { usePlayer } from '../player/PlayerContext'
import { Cover } from './Cover'
import { Icon } from './Icon'
import { popDelay } from '../popDelay'
import { MiniCover } from './MiniCover'
import { markTouched } from '../touched'
import { t, tf } from '../i18n'

export function AlbumCard({ album, showArtist = true, style, stylized = false }: { album: Album; showArtist?: boolean; style?: React.CSSProperties; stylized?: boolean }) {
  const { playTracks } = usePlayer()

  const play = async (event: React.MouseEvent) => {
    event.preventDefault()
    const details = await api.album(album.id)
    playTracks(details.tracks)
  }

  return (
    <Link
      to={`/albums/${album.id}`}
      className="album-card"
      style={style}
      onMouseEnter={markTouched}
    >
      <div className="album-card__art">
        <Cover albumId={album.id} version={album.cover_v} hasCover={album.has_cover} title={album.title} />
        <MiniCover src={album.has_cover ? coverUrl(album.id, album.cover_v) : null} native={stylized} />
        {(album.edition_count ?? 1) > 1 && <span className="album-card__badge">{tf('{} изд.', album.edition_count)}</span>}
        <button className="album-card__play" onClick={play} aria-label={t('Играть')}>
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
  pop?: boolean
  stylized?: boolean
}

export function AlbumGrid({ albums, showArtist = true, clamp = false, pop = false, stylized = false }: AlbumGridProps) {
  return (
    <div className={`album-grid ${clamp ? 'album-grid--clamp' : ''} ${pop ? 'album-grid--pop' : ''}`}>
      {albums.map((album) => (
        <AlbumCard key={album.id} album={album} showArtist={showArtist} style={pop ? popDelay() : undefined} stylized={stylized} />
      ))}
    </div>
  )
}
