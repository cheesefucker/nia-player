import { useEffect } from 'react'
import { Link } from 'react-router-dom'
import { api, formatDuration, isYoutube, trackCover, trackQuality } from '../api'
import { usePlayer } from '../player/PlayerContext'
import { THEME_PRIORITY, useCoverTheme } from '../coverTheme'
import { useFetch } from '../useFetch'
import { useCoverLines } from '../coverLines'
import { Backdrop } from './Backdrop'
import { Cover } from './Cover'
import { Icon } from './Icon'
import { Controls, ProgressBar, TrackActions } from './PlayerControls'
import { SpectrumBars } from './SpectrumBars'

const UP_NEXT_LIMIT = 30

export function NowPlaying({ onClose, onOpenQueue }: { onClose: () => void; onOpenQueue: () => void }) {
  const { current, queue, index, playAt, playing } = usePlayer()
  const albumId = current && !isYoutube(current) ? current.album_id : null
  const album = useFetch(() => (albumId ? api.album(albumId) : Promise.resolve(null)), [albumId])
  useCoverTheme(current ? trackCover(current) : null, THEME_PRIORITY.nowPlaying)
  const lines = useCoverLines(current ? trackCover(current) : null)

  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        onClose()
      }
    }
    window.addEventListener('keydown', onKey)
    document.body.classList.add('no-scroll', 'now-playing-open')
    return () => {
      window.removeEventListener('keydown', onKey)
      document.body.classList.remove('no-scroll', 'now-playing-open')
    }
  }, [onClose])

  if (!current) {
    return null
  }

  const cover = trackCover(current)
  const youtube = isYoutube(current)
  const upNext = queue.slice(index + 1, index + 1 + UP_NEXT_LIMIT)
  const remaining = queue.length - index - 1
  const albumData = album.data && album.data.id === current.album_id ? album.data : null
  const position = albumData ? albumData.tracks.findIndex((t) => t.id === current.id) + 1 : 0

  return (
    <div className="now-playing" role="dialog" aria-label="Сейчас играет">
      <Backdrop src={cover} className="now-playing__backdrop" />
      <SpectrumBars colors={lines?.colors ?? []} active={playing} />

      <div className="now-playing__header">
        <button className="icon-button" onClick={onClose} aria-label="Свернуть" title="Свернуть (Esc)">
          <Icon name="down" size={26} />
        </button>
        <div className="now-playing__context">
          <span>Сейчас играет</span>
          {current.album && <strong>{current.album}</strong>}
        </div>
        <button className="icon-button now-playing__queue-button" onClick={onOpenQueue} aria-label="Очередь">
          <Icon name="queue" />
        </button>
      </div>

      <div className="now-playing__body">
        <div className="now-playing__art">
          <Cover src={cover} title={current.album || current.title} className={`now-playing__cover ${playing ? '' : 'now-playing__cover--paused'}`} />
        </div>

        <div className="now-playing__side">
          <div className="now-playing__meta-row">
            <div className="now-playing__meta">
              <span className="eyebrow now-playing__eyebrow">
                {youtube ? 'YouTube Music' : position > 0 ? `Трек ${position} из ${albumData?.track_count}` : 'Трек'}
              </span>
              <div className="now-playing__title">{current.title}</div>
              {youtube ? (
                <span className="now-playing__artist">{current.artist}</span>
              ) : (
                <Link to={`/artists/${current.album_artist_id}`} className="now-playing__artist">
                  {current.artist}
                </Link>
              )}
              {current.album && (
                <div className="now-playing__album">
                  {youtube ? (
                    current.album
                  ) : (
                    <Link to={`/albums/${current.album_id}`}>
                      {current.album}
                    </Link>
                  )}
                  {albumData?.year ? ` · ${albumData.year}` : ''}
                </div>
              )}
            </div>
            <div className="now-playing__actions">
              <TrackActions track={current} />
            </div>
          </div>

          <div className="now-playing__quality">
            {trackQuality(current).map((part) => (
              <span key={part} className="quality-pill">{part}</span>
            ))}
          </div>

          <div className="now-playing__transport">
            <ProgressBar />
            <Controls large />
          </div>

          <section className="up-next">
            <div className="up-next__header">
              <h3>Далее</h3>
              {remaining > 0 && (
                <button className="link-button" onClick={onOpenQueue}>
                  Вся очередь · {remaining}
                </button>
              )}
            </div>
            {upNext.length === 0 ? (
              <p className="muted small">Очередь закончилась. Включи радио по треку, чтобы продолжить.</p>
            ) : (
              <div className="up-next__list">
                {upNext.map((track, i) => (
                  <button key={`${track.id}-${i}`} className="up-next__item" onClick={() => playAt(index + 1 + i)}>
                    <Cover src={trackCover(track)} title={track.album || track.title} className="up-next__cover" />
                    <span className="up-next__meta">
                      <span className="up-next__title">{track.title}</span>
                      <span className="up-next__artist">
                        {isYoutube(track) && <span className="yt-badge">YT</span>}
                        {track.artist}
                      </span>
                    </span>
                    <span className="up-next__time">{formatDuration(track.duration)}</span>
                  </button>
                ))}
              </div>
            )}
          </section>
        </div>
      </div>
    </div>
  )
}
