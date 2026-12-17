import { Link } from 'react-router-dom'
import { formatDuration, isYoutube, trackCover } from '../api'
import type { Track } from '../api'
import { usePlayer } from '../player/PlayerContext'
import { Cover } from './Cover'
import { Icon } from './Icon'
import { t, tf } from '../i18n'

interface TrackListProps {
  tracks: Track[]
  showAlbum?: boolean
  showCover?: boolean
  header?: boolean
}

export function TrackList({ tracks, showAlbum = false, showCover = false, header = false }: TrackListProps) {
  const { current, playing, playTracks, addToQueue, startRadio } = usePlayer()
  const discs = new Set(tracks.map((t) => t.disc_no ?? 1))
  const multiDisc = discs.size > 1

  return (
    <div className="track-list">
      {header && (
        <div className="track-list__header">
          <span>#</span>
          <span>{t('Название')}</span>
          <span className="track-list__header-time">
            <Icon name="clock" size={16} />
          </span>
        </div>
      )}
      {tracks.map((track, i) => {
        const active = current?.id === track.id
        const showDisc = multiDisc && (i === 0 || (tracks[i - 1].disc_no ?? 1) !== (track.disc_no ?? 1))
        return (
          <div key={`${track.id}-${i}`}>
            {showDisc && <div className="track-list__disc">{tf('Диск {}', track.disc_no ?? 1)}</div>}
            <div
              className={`track-row ${active ? 'track-row--active' : ''}`}
              onClick={() => playTracks(tracks, i)}
              role="button"
            >
              <div className="track-row__num">
                {active && playing ? <span className="eq"><i /><i /><i /></span> : showCover ? null : track.track_no ?? i + 1}
                {showCover && !(active && playing) && (
                  <Cover src={trackCover(track)} title={track.album || track.title} className="track-row__cover" />
                )}
              </div>
              <div className="track-row__main">
                <div className="track-row__title">{track.title}</div>
                <div className="track-row__sub">
                  {track.artist}
                  {showAlbum && track.album && (
                    <>
                      {' · '}
                      {isYoutube(track) ? (
                        track.ytm_album_id ? (
                          <Link to={`/ytm/album/${track.ytm_album_id}`} onClick={(e) => e.stopPropagation()}>
                            {track.album}
                          </Link>
                        ) : (
                          track.album
                        )
                      ) : (
                        <Link to={`/albums/${track.album_id}`} onClick={(e) => e.stopPropagation()}>
                          {track.album}
                        </Link>
                      )}
                    </>
                  )}
                </div>
              </div>
              <span className={`track-row__format ${isYoutube(track) ? 'track-row__format--yt' : ''}`}>
                {isYoutube(track) ? 'YT' : track.format}
              </span>
              <button
                className="icon-button track-row__action"
                onClick={(e) => {
                  e.stopPropagation()
                  startRadio(track)
                }}
                aria-label={t('Радио по треку')}
                title={t('Радио по треку')}
              >
                <Icon name="radio" size={18} />
              </button>
              <button
                className="icon-button track-row__action"
                onClick={(e) => {
                  e.stopPropagation()
                  addToQueue([track])
                }}
                aria-label={t('В очередь')}
              >
                <Icon name="plus" size={18} />
              </button>
              <div className="track-row__time">{track.duration ? formatDuration(track.duration) : ''}</div>
            </div>
          </div>
        )
      })}
    </div>
  )
}
