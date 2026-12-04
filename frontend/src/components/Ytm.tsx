import { Link } from 'react-router-dom'
import { remoteImage } from '../api'
import type { YtmAlbumCard, YtmArtistCard } from '../api'
import { Cover } from './Cover'
import { t } from '../i18n'

export const TYPE_LABELS: Record<string, string> = {
  Album: t('Альбом'),
  Single: t('Сингл'),
  EP: 'EP',
}

export function YtmAlbumGrid({ albums, showArtist = true }: { albums: YtmAlbumCard[]; showArtist?: boolean }) {
  return (
    <div className="album-grid">
      {albums.map((album) => (
        <Link key={album.browse_id} to={`/ytm/album/${album.browse_id}`} className="album-card">
          <div className="album-card__art">
            <Cover src={remoteImage(album.thumbnail)} title={album.title} />
          </div>
          <div className="album-card__title">{album.title}</div>
          <div className="album-card__sub">
            {[showArtist ? album.artist : null, album.type ? TYPE_LABELS[album.type] ?? album.type : null, album.year]
              .filter(Boolean)
              .join(' · ')}
          </div>
        </Link>
      ))}
    </div>
  )
}

export function YtmArtistRow({ artists }: { artists: YtmArtistCard[] }) {
  return (
    <div className="artist-row">
      {artists.map((artist) => (
        <Link key={artist.browse_id} to={`/ytm/artist/${artist.browse_id}`} className="artist-card">
          <Cover src={remoteImage(artist.thumbnail)} title={artist.name} className="artist-card__image" />
          <div className="artist-card__name">{artist.name}</div>
        </Link>
      ))}
    </div>
  )
}
