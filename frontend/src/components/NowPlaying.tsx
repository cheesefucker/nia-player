import { useEffect, useState } from 'react'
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
const PANEL_KEY = 'ponos.nowPlayingPanel'

export function NowPlaying({ onClose, onOpenQueue, closing = false }: { onClose: () => void; onOpenQueue: () => void; closing?: boolean }) {
  const { current, queue, index, playAt, playing } = usePlayer()
  const albumId = current && !isYoutube(current) ? current.album_id : null
  const album = useFetch(() => (albumId ? api.album(albumId) : Promise.resolve(null)), [albumId])
  useCoverTheme(current ? trackCover(current) : null, THEME_PRIORITY.nowPlaying)
  const lines = useCoverLines(current ? trackCover(current) : null)
  const [panelOpen, setPanelOpen] = useState(() => localStorage.getItem(PANEL_KEY) !== '0')

  const togglePanel = () => {
    setPanelOpen((open) => {
      localStorage.setItem(PANEL_KEY, open ? '0' : '1')
      return !open
    })
  }

  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        onClose()
      }
    }
    window.addEventListener('keydown', onKey)
    return () => {
      window.removeEventListener('keydown', onKey)
    }
  }, [onClose])

  useEffect(() => {
    if (closing) {
      return
    }
    document.body.classList.add('no-scroll', 'now-playing-open')
    return () => {
      document.body.classList.remove('no-scroll', 'now-playing-open')
    }
  }, [closing])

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
    <div className={`now-playing ${closing ? 'is-closing' : ''}`} role="dialog" aria-label="Сейчас играет">
      <Backdrop src={cover} className="now-playing__backdrop" />
      <SpectrumBars colors={lines?.colors ?? []} active={playing} />
      <div className="now-playing__marquee" aria-hidden="true">
        <div key={current.title} className="now-playing__marquee-track">
          {[0, 1, 2, 3].map((copy) => (
            <span key={copy}>{current.title}</span>
          ))}
        </div>
      </div>

      <div className="now-playing__header">
        <button className="icon-button" onClick={onClose} aria-label="Свернуть" title="Свернуть (Esc)">
          <Icon name="down" size={26} />
        </button>
        <button
          className={`icon-button now-playing__queue-button ${panelOpen ? 'icon-button--on' : ''}`}
          onClick={togglePanel}
          aria-label="Информация и очередь"
          title="Информация и очередь"
        >
          <Icon name="queue" />
        </button>
      </div>

      <div className={`now-playing__body ${panelOpen ? '' : 'is-panel-hidden'}`}>
        <div className="now-playing__art">
          <Cover src={cover} title={current.album || current.title} className={`now-playing__cover ${playing ? '' : 'now-playing__cover--paused'}`} />
        </div>

        <div className="now-playing__side">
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
                {youtube ? <span>{current.artist}</span> : <Link to={`/artists/${current.album_artist_id}`}>{current.artist}</Link>}
                {current.album && (
                  <>
                    <span className="now-playing__slash">/</span>
                    {youtube ? <span>{current.album}</span> : <Link to={`/albums/${current.album_id}`}>{current.album}</Link>}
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
