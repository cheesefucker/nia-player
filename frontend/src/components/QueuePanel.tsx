import { formatDuration, isYoutube, trackCover } from '../api'
import { usePlayer } from '../player/PlayerContext'
import { Cover } from './Cover'
import { Icon } from './Icon'
import { TrackMeta } from './TrackMeta'
import { t } from '../i18n'

export function QueuePanel({ onClose, closing = false }: { onClose: () => void; closing?: boolean }) {
  const { queue, index, playAt, removeAt } = usePlayer()
  return (
    <aside className={`queue-panel ${closing ? 'is-closing' : ''}`}>
      <div className="queue-panel__header">
        <h3>{t('Очередь')} · {queue.length}</h3>
        <button className="icon-button" onClick={onClose} aria-label={t('Закрыть')}>
          <Icon name="close" />
        </button>
      </div>
      <div className="queue-panel__now">
        <TrackMeta />
      </div>
      <div className="queue-panel__list">
        {queue.map((track, i) => (
          <div
            key={`${track.id}-${i}`}
            className={`queue-item ${i === index ? 'queue-item--active' : ''} ${i < index ? 'queue-item--past' : ''}`}
            onClick={() => playAt(i)}
          >
            <Cover src={trackCover(track)} title={track.album || track.title} className="queue-item__cover" />
            <div className="queue-item__meta">
              <div className="queue-item__title">{track.title}</div>
              <div className="queue-item__artist">
                {isYoutube(track) && <span className="yt-badge">YT</span>}
                {track.artist}
              </div>
            </div>
            <span className="queue-item__time">{formatDuration(track.duration)}</span>
            {i !== index && (
              <button
                className="icon-button"
                onClick={(e) => {
                  e.stopPropagation()
                  removeAt(i)
                }}
                aria-label={t('Убрать')}
              >
                <Icon name="close" size={16} />
              </button>
            )}
          </div>
        ))}
      </div>
    </aside>
  )
}
