import { useCallback, useRef, useState } from 'react'
import { useSearchParams } from 'react-router-dom'
import { isYoutube, trackCover } from '../api'
import { THEME_PRIORITY, useCoverTheme } from '../coverTheme'
import { usePlayer } from '../player/PlayerContext'
import { useExitTransition } from '../useExitTransition'
import { Cover } from './Cover'
import { Icon } from './Icon'
import { NowPlaying } from './NowPlaying'
import { Controls, MiniProgress, ProgressBar, TrackActions, VolumeControl } from './PlayerControls'
import { QueuePanel } from './QueuePanel'

const NOW_PLAYING_PARAM = 'np'

export function PlayerBar() {
  const { current, playing, toggle, next, quality, setQuality, radioLoading, radioError } = usePlayer()
  useCoverTheme(current ? trackCover(current) : null, THEME_PRIORITY.playing)
  const [queueOpen, setQueueOpen] = useState(false)
  const [searchParams, setSearchParams] = useSearchParams()
  const openedHereRef = useRef(false)
  const expanded = searchParams.get(NOW_PLAYING_PARAM) === '1'

  const open = useCallback(() => {
    openedHereRef.current = true
    setSearchParams((params) => {
      params.set(NOW_PLAYING_PARAM, '1')
      return params
    })
  }, [setSearchParams])

  const close = useCallback(() => {
    if (openedHereRef.current) {
      openedHereRef.current = false
      history.back()
      return
    }
    setSearchParams(
      (params) => {
        params.delete(NOW_PLAYING_PARAM)
        return params
      },
      { replace: true },
    )
  }, [setSearchParams])

  const toggleExpanded = () => {
    if (expanded) {
      close()
    } else {
      open()
    }
  }

  const openQueue = useCallback(() => setQueueOpen(true), [])
  const nowPlaying = useExitTransition(expanded && !!current, 260)
  const queue = useExitTransition(queueOpen, 220)

  if (!current) {
    return null
  }

  return (
    <>
      <div className={`player-bar ${expanded ? 'player-bar--expanded' : ''}`}>
        <MiniProgress />
        <div className="player-bar__track" onClick={toggleExpanded} title={expanded ? 'Свернуть' : 'Сейчас играет'}>
          <div className="player-bar__art">
            <Cover src={trackCover(current)} title={current.album || current.title} className="player-bar__cover" />
            <span className="player-bar__expand">
              <Icon name={expanded ? 'down' : 'up'} size={20} />
            </span>
          </div>
          <div className="player-bar__meta">
            <div className="player-bar__title">{current.title}</div>
            <div className="player-bar__artist">
              {isYoutube(current) && <span className="yt-badge">YT</span>}
              {current.artist}
            </div>
          </div>
        </div>

        <div className="player-bar__center">
          <Controls />
          <ProgressBar />
        </div>

        <div className="player-bar__right">
          <TrackActions track={current} />
          <select
            className="quality-select"
            value={quality}
            onChange={(e) => setQuality(e.target.value as typeof quality)}
            title="Качество"
          >
            <option value="original">Оригинал</option>
            <option value="high">Opus 160</option>
            <option value="low">Opus 64</option>
          </select>
          <button className={`icon-button ${queueOpen ? 'icon-button--on' : ''}`} onClick={() => setQueueOpen((o) => !o)} aria-label="Очередь" title="Очередь">
            <Icon name="queue" />
          </button>
          <button
            className={`icon-button ${expanded ? 'icon-button--on' : ''}`}
            onClick={toggleExpanded}
            aria-label="Сейчас играет"
            title="Сейчас играет"
          >
            <Icon name="expand" size={18} />
          </button>
          <VolumeControl />
        </div>

        <div className="player-bar__mobile-actions">
          <button
            className="icon-button"
            data-toggle-play
            onClick={(e) => {
              e.stopPropagation()
              toggle()
            }}
            aria-label={playing ? 'Пауза' : 'Играть'}
          >
            <Icon name={playing ? 'pause' : 'play'} size={26} />
          </button>
          <button
            className="icon-button"
            onClick={(e) => {
              e.stopPropagation()
              next()
            }}
            aria-label="Вперёд"
          >
            <Icon name="next" size={24} />
          </button>
        </div>
      </div>

      {nowPlaying.mounted && <NowPlaying onClose={close} onOpenQueue={openQueue} closing={nowPlaying.closing} />}
      {queue.mounted && <QueuePanel onClose={() => setQueueOpen(false)} closing={queue.closing} />}
      {(radioLoading || radioError) && (
        <div className={`toast ${radioError ? 'toast--error' : ''}`}>
          {radioLoading ? 'Собираю радио…' : `Радио: ${radioError}`}
        </div>
      )}
    </>
  )
}
