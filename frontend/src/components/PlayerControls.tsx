import { useState } from 'react'
import { api, formatDuration, isYoutube } from '../api'
import type { Track } from '../api'
import { usePlayer, usePlayerTime } from '../player/PlayerContext'
import { Icon } from './Icon'
import { SleepTimer } from './SleepTimer'
import { t, tm } from '../i18n'

export function ProgressBar({ className = '' }: { className?: string }) {
  const { seek } = usePlayer()
  const { position, duration } = usePlayerTime()
  const percent = duration > 0 ? (position / duration) * 100 : 0
  return (
    <div className={`progress ${className}`}>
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
        aria-label={t('Позиция')}
      />
      <span className="progress__time">{formatDuration(duration)}</span>
    </div>
  )
}

export function MiniProgress() {
  const { position, duration } = usePlayerTime()
  const percent = duration > 0 ? (position / duration) * 100 : 0
  return <div className="mini-progress" style={{ width: `${percent}%` }} />
}

export function Controls({ large = false }: { large?: boolean }) {
  const { playing, toggle, next, prev, shuffle, toggleShuffle, repeat, cycleRepeat } = usePlayer()
  return (
    <div className={`controls ${large ? 'controls--large' : ''}`}>
      <button className={`icon-button ${shuffle ? 'icon-button--on' : ''}`} onClick={toggleShuffle} aria-label={t('Перемешать')} title={t('Перемешать')}>
        <Icon name="shuffle" size={large ? 22 : 18} />
      </button>
      <button className="icon-button" onClick={prev} aria-label={t('Назад')}>
        <Icon name="prev" size={large ? 30 : 22} />
      </button>
      <button className="play-button" data-toggle-play onClick={toggle} aria-label={playing ? t('Пауза') : t('Играть')}>
        <Icon name={playing ? 'pause' : 'play'} size={large ? 32 : 22} />
      </button>
      <button className="icon-button" onClick={next} aria-label={t('Вперёд')}>
        <Icon name="next" size={large ? 30 : 22} />
      </button>
      <button
        className={`icon-button ${repeat !== 'off' ? 'icon-button--on' : ''}`}
        onClick={cycleRepeat}
        aria-label={t('Повтор')}
        title={t('Повтор')}
      >
        <Icon name="repeat" size={large ? 22 : 18} />
        {repeat === 'one' && <span className="badge">1</span>}
      </button>
      <SleepTimer large={large} />
    </div>
  )
}

export function TrackActions({ track }: { track: Track }) {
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
        aria-label={t('Радио по треку')}
        title={t('Радио по треку')}
      >
        <Icon name="radio" />
      </button>
      {youtube && (
        <button
          className={`icon-button ${isSaved ? 'icon-button--on' : ''}`}
          onClick={save}
          disabled={isSaved}
          aria-label={t('Скачать в библиотеку')}
          title={saveError ? tm(saveError) : isSaved ? t('Качается в библиотеку') : t('Скачать в библиотеку (YouTube, Opus)')}
        >
          <Icon name={isSaved ? 'check' : 'download'} />
        </button>
      )}
    </>
  )
}

export function VolumeControl() {
  const { volume, setVolume } = usePlayer()
  return (
    <div className="volume">
      <button className="icon-button" onClick={() => setVolume(volume > 0 ? 0 : 1)} aria-label={t('Громкость')}>
        <Icon name={volume > 0 ? 'volume' : 'mute'} size={18} />
      </button>
      <input
        className="range range--volume"
        type="range"
        min={0}
        max={1}
        step={0.01}
        value={volume}
        style={{ '--fill': `${volume * 100}%` } as React.CSSProperties}
        onChange={(e) => setVolume(Number(e.target.value))}
        aria-label={t('Громкость')}
      />
    </div>
  )
}
