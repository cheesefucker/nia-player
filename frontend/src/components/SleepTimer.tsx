import { useEffect, useRef, useState } from 'react'
import { formatDuration } from '../api'
import { SLEEP_PRESETS, usePlayer } from '../player/PlayerContext'
import { Icon } from './Icon'
import { t, tf } from '../i18n'

export function SleepTimer({ large = false }: { large?: boolean }) {
  const { sleepMinutes, sleepRemaining, setSleepTimer } = usePlayer()
  const [open, setOpen] = useState(false)
  const wrapRef = useRef<HTMLDivElement>(null)

  useEffect(() => {
    if (!open) {
      return
    }
    const onPointerDown = (event: PointerEvent) => {
      if (!wrapRef.current?.contains(event.target as Node)) {
        setOpen(false)
      }
    }
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        setOpen(false)
      }
    }
    window.addEventListener('pointerdown', onPointerDown)
    window.addEventListener('keydown', onKey)
    return () => {
      window.removeEventListener('pointerdown', onPointerDown)
      window.removeEventListener('keydown', onKey)
    }
  }, [open])

  const active = sleepMinutes !== null
  const remainingMinutes = Math.max(1, Math.ceil(sleepRemaining / 60))

  return (
    <div className="sleep-timer" ref={wrapRef}>
      <button
        className={`icon-button ${active ? 'icon-button--on' : ''}`}
        onClick={() => setOpen((value) => !value)}
        aria-label={t('Таймер сна')}
        title={active ? tf('Остановится через {}', formatDuration(sleepRemaining)) : t('Таймер сна')}
      >
        <Icon name={active ? 'moon' : 'clock'} size={large ? 22 : 18} />
        {active && <span className="badge">{remainingMinutes}</span>}
      </button>
      {open && (
        <div className="sleep-timer__menu" role="menu">
          <div className="sleep-timer__title">{t('Таймер сна')}</div>
          {SLEEP_PRESETS.map((minutes) => (
            <button
              key={minutes}
              className={`sleep-timer__option ${sleepMinutes === minutes ? 'sleep-timer__option--on' : ''}`}
              role="menuitemradio"
              aria-checked={sleepMinutes === minutes}
              onClick={() => {
                setSleepTimer(minutes)
                setOpen(false)
              }}
            >
              {tf('{} мин', minutes)}
            </button>
          ))}
          {active && (
            <button
              className="sleep-timer__option sleep-timer__option--cancel"
              role="menuitem"
              onClick={() => {
                setSleepTimer(null)
                setOpen(false)
              }}
            >
              {t('Отменить таймер')}
            </button>
          )}
        </div>
      )}
    </div>
  )
}