import { useCallback, useState } from 'react'
import { isYoutube, trackCover } from '../api'
import { usePlayer } from '../player/PlayerContext'
import { Cover } from './Cover'
import { Icon } from './Icon'
import { NowPlaying } from './NowPlaying'
import { Controls, MiniProgress, ProgressBar, TrackActions, VolumeControl } from './PlayerControls'
import { QueuePanel } from './QueuePanel'

export function PlayerBar() {
  const { current, playing, toggle, next, quality, setQuality, radioLoading, radioError } = usePlayer()
  const [queueOpen, setQueueOpen] = useState(false)
  const [expanded, setExpanded] = useState(false)
  const close = useCallback(() => setExpanded(false), [])
  const openQueue = useCallback(() => setQueueOpen(true), [])

  if (!current) {
    return null
  }

  return (
    <>
      <div className={`player-bar ${expanded ? 'player-bar--expanded' : ''}`}>
        <MiniProgress />
        <div className="player-bar__track" onClick={() => setExpanded((e) => !e)} title={expanded ? 'Свернуть' : 'Сейчас играет'}>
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
            onClick={() => setExpanded((e) => !e)}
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

      {expanded && <NowPlaying onClose={close} onOpenQueue={openQueue} />}
      {queueOpen && <QueuePanel onClose={() => setQueueOpen(false)} />}
      {(radioLoading || radioError) && (
        <div className={`toast ${radioError ? 'toast--error' : ''}`}>
          {radioLoading ? 'Собираю радио…' : `Радио: ${radioError}`}
        </div>
      )}
    </>
  )
}
