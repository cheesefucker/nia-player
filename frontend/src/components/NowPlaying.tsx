import { useEffect, useRef, useState } from 'react'
import { formatDuration, isYoutube, trackCover } from '../api'
import { usePlayer } from '../player/PlayerContext'
import { THEME_PRIORITY, useCoverTheme } from '../coverTheme'
import { useCoverLines } from '../coverLines'
import { AlbumWall } from './AlbumWall'
import { Backdrop } from './Backdrop'
import { Cover } from './Cover'
import { Icon } from './Icon'
import { Controls, ProgressBar } from './PlayerControls'
import { SpectrumBars } from './SpectrumBars'
import { TitleBand } from './TitleBand'
import { TrackMeta } from './TrackMeta'
import { t } from '../i18n'

const UP_NEXT_LIMIT = 30
const MOBILE_WIDTH = 760
const SPECTRUM_COUNT = 28
const SPECTRUM_MAX_HEIGHT = 0.92
const MOBILE_SPECTRUM_COUNT = 12
const MOBILE_SPECTRUM_MAX_HEIGHT = 0.5

export function NowPlaying({ onClose, onOpenQueue, closing = false }: { onClose: () => void; onOpenQueue: () => void; closing?: boolean }) {
  const { current, queue, index, playAt, playing } = usePlayer()
  useCoverTheme(current ? trackCover(current) : null, THEME_PRIORITY.nowPlaying)
  const lines = useCoverLines(current ? trackCover(current) : null)
  const dockRef = useRef<HTMLDivElement>(null)
  const [dockVisible, setDockVisible] = useState(false)
  const [mobile, setMobile] = useState(() => window.innerWidth <= MOBILE_WIDTH)

  useEffect(() => {
    const onResize = () => {
      setMobile(window.innerWidth <= MOBILE_WIDTH)
    }
    window.addEventListener('resize', onResize)
    return () => {
      window.removeEventListener('resize', onResize)
    }
  }, [])

  useEffect(() => {
    const dock = dockRef.current
    if (!dock) {
      return
    }
    const nearBottomEdge = 90
    let hideTimer: number | undefined

    const showDock = () => {
      if (hideTimer !== undefined) {
        window.clearTimeout(hideTimer)
        hideTimer = undefined
      }
      setDockVisible(true)
    }

    const scheduleHide = () => {
      if (hideTimer !== undefined) {
        window.clearTimeout(hideTimer)
      }
      hideTimer = window.setTimeout(() => {
        hideTimer = undefined
        setDockVisible(false)
      }, 400)
    }

    const onMove = (event: MouseEvent) => {
      if (event.clientY >= window.innerHeight - nearBottomEdge) {
        showDock()
      } else {
        scheduleHide()
      }
    }

    const onEnter = () => {
      showDock()
    }

    const onLeave = () => {
      scheduleHide()
    }

    window.addEventListener('mousemove', onMove)
    dock.addEventListener('mouseenter', onEnter)
    dock.addEventListener('mouseleave', onLeave)
    return () => {
      if (hideTimer !== undefined) {
        window.clearTimeout(hideTimer)
      }
      window.removeEventListener('mousemove', onMove)
      dock.removeEventListener('mouseenter', onEnter)
      dock.removeEventListener('mouseleave', onLeave)
    }
  }, [])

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
  const upNext = queue.slice(index + 1, index + 1 + UP_NEXT_LIMIT)
  const remaining = queue.length - index - 1

  return (
    <div className={`now-playing ${closing ? 'is-closing' : ''}`} role="dialog" aria-label={t('Сейчас играет')}>
      <AlbumWall text={current.album} />
      <SpectrumBars
        colors={lines?.colors ?? []}
        active={playing}
        count={mobile ? MOBILE_SPECTRUM_COUNT : SPECTRUM_COUNT}
        maxHeight={mobile ? MOBILE_SPECTRUM_MAX_HEIGHT : SPECTRUM_MAX_HEIGHT}
      />
      <Backdrop src={cover} className="now-playing__backdrop" opaque />
      <TitleBand artist={current.artist} title={current.title} active={playing} cover={cover} />
      <div ref={dockRef} className={`now-playing__dock ${dockVisible ? 'is-visible' : ''}`}>
        <ProgressBar />
        <Controls large />
      </div>

      <div className="now-playing__header">
        <button className="icon-button" onClick={onClose} aria-label={t('Свернуть')} title={t('Свернуть (Esc)')}>
          <Icon name="down" size={26} />
        </button>
        <button className="icon-button now-playing__queue-button" onClick={onOpenQueue} aria-label={t('Информация и очередь')} title={t('Информация и очередь')}>
          <Icon name="queue" />
        </button>
      </div>

      <div className="now-playing__body">
        <div className="now-playing__art">
          <Cover src={cover} title={current.album || current.title} className={`now-playing__cover ${playing ? '' : 'now-playing__cover--paused'}`} />
        </div>

        <div className="now-playing__side">
          <TrackMeta />

          <div className="now-playing__transport">
            <ProgressBar />
            <Controls large />
          </div>

          <section className="up-next">
            <div className="up-next__header">
              <h3>{t('Далее')}</h3>
              {remaining > 0 && (
                <button className="link-button" onClick={onOpenQueue}>
                  {t('Вся очередь')} · {remaining}
                </button>
              )}
            </div>
            {upNext.length === 0 ? (
              <p className="muted small">{t('Очередь закончилась. Включи радио по треку, чтобы продолжить.')}</p>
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
