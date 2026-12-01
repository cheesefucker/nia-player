import { useState } from 'react'
import { Link } from 'react-router-dom'
import { api, formatDuration, isYoutube, trackCover } from '../api'
import type { Track } from '../api'
import { usePlayer, usePlayerTime } from '../player/PlayerContext'
import { Cover } from './Cover'
import { Icon } from './Icon'
import { QueuePanel } from './QueuePanel'

function ProgressBar() {
  const { seek } = usePlayer()
  const { position, duration } = usePlayerTime()
  const percent = duration > 0 ? (position / duration) * 100 : 0
  return (
    <div className="progress">
      <span className="progress__time">{formatDuration(position)}</span>
      <input
        className="range"
        type="range"
        min={0}
        max={duration || 0}
        step={0.1}
        value={position}
        style={{ '--fill': `${percent}%` } as React.CSSProperties}
        onChange={(e) => seek(Number(e.target.value))}
      />
      <span className="progress__time">{formatDuration(duration)}</span>
    </div>
  )
}

function MiniProgress() {
  const { position, duration } = usePlayerTime()
  const percent = duration > 0 ? (position / duration) * 100 : 0
  return <div className="mini-progress" style={{ width: `${percent}%` }} />
}

function Controls({ large = false }: { large?: boolean }) {
  const { playing, toggle, next, prev, shuffle, toggleShuffle, repeat, cycleRepeat } = usePlayer()
  return (
    <div className={`controls ${large ? 'controls--large' : ''}`}>
      <button className={`icon-button ${shuffle ? 'icon-button--on' : ''}`} onClick={toggleShuffle} aria-label="Перемешать">
        <Icon name="shuffle" size={18} />
      </button>
      <button className="icon-button" onClick={prev} aria-label="Назад">
        <Icon name="prev" size={large ? 30 : 22} />
      </button>
      <button className="play-button" onClick={toggle} aria-label={playing ? 'Пауза' : 'Играть'}>
        <Icon name={playing ? 'pause' : 'play'} size={large ? 32 : 22} />
      </button>
      <button className="icon-button" onClick={next} aria-label="Вперёд">
        <Icon name="next" size={large ? 30 : 22} />
      </button>
      <button
        className={`icon-button ${repeat !== 'off' ? 'icon-button--on' : ''}`}
        onClick={cycleRepeat}
        aria-label="Повтор"
      >
        <Icon name="repeat" size={18} />
        {repeat === 'one' && <span className="badge">1</span>}
      </button>
    </div>
  )
}

function TrackActions({ track }: { track: Track }) {
  const { startRadio, radioLoading } = usePlayer()
  const [saved, setSaved] = useState<string | null>(null)
  const [saveError, setSaveError] = useState<string | null>(null)
  const youtube = isYoutube(track)
  const isSaved = saved === track.video_id

  const save = async () => {
    setSaveError(null)
    try {
      await api.youtubeDownload(track)
      setSaved(track.video_id ?? null)
    } catch (e) {
      setSaveError((e as Error).message)
    }
  }

  return (
    <>
      <button
        className={`icon-button ${radioLoading ? 'icon-button--busy' : ''}`}
        onClick={() => startRadio(track)}
        disabled={radioLoading}
        aria-label="Радио по треку"
        title="Радио по треку"
      >
        <Icon name="radio" />
      </button>
      {youtube && (
        <button
          className={`icon-button ${isSaved ? 'icon-button--on' : ''}`}
          onClick={save}
          disabled={isSaved}
          aria-label="Скачать в библиотеку"
          title={saveError ?? (isSaved ? 'Качается в библиотеку' : 'Скачать в библиотеку (YouTube, Opus)')}
        >
          <Icon name={isSaved ? 'check' : 'download'} />
        </button>
      )}
    </>
  )
}

export function PlayerBar() {
  const { current, playing, toggle, next, volume, setVolume, quality, setQuality, radioLoading, radioError } = usePlayer()
  const [queueOpen, setQueueOpen] = useState(false)
  const [expanded, setExpanded] = useState(false)

  if (!current) {
    return null
  }

  return (
    <>
      <div className="player-bar">
        <MiniProgress />
        <div className="player-bar__track" onClick={() => setExpanded(true)}>
          <Cover src={trackCover(current)} title={current.album || current.title} className="player-bar__cover" />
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
          <button className={`icon-button ${queueOpen ? 'icon-button--on' : ''}`} onClick={() => setQueueOpen((o) => !o)} aria-label="Очередь">
            <Icon name="queue" />
          </button>
          <Icon name="volume" size={18} />
          <input
            className="range range--volume"
            type="range"
            min={0}
            max={1}
            step={0.01}
            value={volume}
            style={{ '--fill': `${volume * 100}%` } as React.CSSProperties}
            onChange={(e) => setVolume(Number(e.target.value))}
          />
        </div>

        <div className="player-bar__mobile-actions">
          <button className="icon-button" onClick={toggle} aria-label={playing ? 'Пауза' : 'Играть'}>
            <Icon name={playing ? 'pause' : 'play'} size={26} />
          </button>
          <button className="icon-button" onClick={next} aria-label="Вперёд">
            <Icon name="next" size={24} />
          </button>
        </div>
      </div>

      {expanded && (
        <div className="now-playing">
          <div className="now-playing__header">
            <button className="icon-button" onClick={() => setExpanded(false)} aria-label="Свернуть">
              <Icon name="down" size={26} />
            </button>
            <span>Сейчас играет</span>
            <button className="icon-button" onClick={() => setQueueOpen(true)} aria-label="Очередь">
              <Icon name="queue" />
            </button>
          </div>
          <Cover src={trackCover(current)} title={current.album || current.title} className="now-playing__cover" />
          <div className="now-playing__meta-row">
            <div className="now-playing__meta">
              <div className="now-playing__title">{current.title}</div>
              {isYoutube(current) ? (
                <>
                  <span className="now-playing__artist">{current.artist}</span>
                  <span className="now-playing__album">{current.album}</span>
                </>
              ) : (
                <>
                  <Link to={`/artists/${current.album_artist_id}`} onClick={() => setExpanded(false)} className="now-playing__artist">
                    {current.artist}
                  </Link>
                  <Link to={`/albums/${current.album_id}`} onClick={() => setExpanded(false)} className="now-playing__album">
                    {current.album}
                  </Link>
                </>
              )}
            </div>
            <div className="now-playing__actions">
              <TrackActions track={current} />
            </div>
          </div>
          <ProgressBar />
          <Controls large />
          <div className="now-playing__info">
            {isYoutube(current) ? (
              'YouTube · не в библиотеке'
            ) : (
              <>
                {current.format.toUpperCase()}
                {current.bit_depth && current.bit_depth > 16 ? ` · ${current.bit_depth} bit` : ''}
                {current.bitrate ? ` · ${current.bitrate} kbps` : ''}
                {current.sample_rate ? ` · ${(current.sample_rate / 1000).toFixed(1)} kHz` : ''}
              </>
            )}
          </div>
        </div>
      )}

      {queueOpen && <QueuePanel onClose={() => setQueueOpen(false)} />}
      {(radioLoading || radioError) && (
        <div className={`toast ${radioError ? 'toast--error' : ''}`}>
          {radioLoading ? 'Собираю радио…' : `Радио: ${radioError}`}
        </div>
      )}
    </>
  )
}
