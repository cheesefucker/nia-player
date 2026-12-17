import { Link } from 'react-router-dom'
import { api, isYoutube, trackQuality } from '../api'
import { usePlayer } from '../player/PlayerContext'
import { useFetch } from '../useFetch'
import { TrackActions } from './PlayerControls'

export function TrackMeta() {
  const { current } = usePlayer()
  const albumId = current && !isYoutube(current) ? current.album_id : null
  const album = useFetch(() => (albumId ? api.album(albumId) : Promise.resolve(null)), [albumId])

  if (!current) {
    return null
  }
  const youtube = isYoutube(current)
  const albumData = album.data && album.data.id === current.album_id ? album.data : null
  const position = albumData ? albumData.tracks.findIndex((t) => t.id === current.id) + 1 : 0

  return (
    <div className="now-playing__meta-row">
      <div className="now-playing__meta">
        <div className="now-playing__index">
          {position > 0 && albumData ? (
            <span className="now-playing__position">
              {String(position).padStart(2, '0')}/{String(albumData.track_count).padStart(2, '0')}
            </span>
          ) : null}
          {trackQuality(current).join(' · ')}
        </div>
        <div className="now-playing__title">{current.title}</div>
        <div className="now-playing__credits">
          {youtube ? (
            current.ytm_artist_id ? <Link to={`/ytm/artist/${current.ytm_artist_id}`}>{current.artist}</Link> : <span>{current.artist}</span>
          ) : (
            <Link to={`/artists/${current.album_artist_id}`}>{current.artist}</Link>
          )}
          {current.album && (
            <>
              <span className="now-playing__slash">/</span>
              {youtube ? (
                current.ytm_album_id ? <Link to={`/ytm/album/${current.ytm_album_id}`}>{current.album}</Link> : <span>{current.album}</span>
              ) : (
                <Link to={`/albums/${current.album_id}`}>{current.album}</Link>
              )}
            </>
          )}
          {albumData?.year ? (
            <>
              <span className="now-playing__slash">/</span>
              <span>{albumData.year}</span>
            </>
          ) : null}
        </div>
      </div>
      <div className="now-playing__actions">
        <TrackActions track={current} />
      </div>
    </div>
  )
}
