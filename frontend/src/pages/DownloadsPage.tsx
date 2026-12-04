import { useCallback, useEffect, useRef, useState } from 'react'
import { useNavigate, useSearchParams } from 'react-router-dom'
import { api, formatBytes, formatDuration } from '../api'
import type { Download, SourcesStatus } from '../api'
import { Icon } from '../components/Icon'
import { t, tf, tm } from '../i18n'

const STATUS_LABELS: Record<Download['status'], string> = {
  queued: t('В очереди'),
  downloading: t('Качается'),
  importing: t('Импорт'),
  done: t('В библиотеке'),
  error: t('Ошибка'),
}

const SOURCE_LABELS: Record<Download['source'], string> = {
  torrent: t('Торрент'),
  soulseek: 'Soulseek',
  youtube: 'YouTube',
}

export function DownloadsPage() {
  const [params, setParams] = useSearchParams()
  const navigate = useNavigate()
  const [items, setItems] = useState<Download[]>([])
  const [sources, setSources] = useState<SourcesStatus | null>(null)
  const [magnet, setMagnet] = useState('')
  const [message, setMessage] = useState<{ text: string; error: boolean } | null>(null)
  const [dragging, setDragging] = useState(false)
  const fileInput = useRef<HTMLInputElement>(null)
  const handledParams = useRef(false)

  const refresh = useCallback(async () => {
    try {
      setItems(await api.downloads())
    } catch {
      // keep previous list
    }
  }, [])

  useEffect(() => {
    let timer = 0
    const tick = async () => {
      await refresh()
      timer = window.setTimeout(tick, 2000)
    }
    tick()
    api.sourcesStatus().then(setSources).catch(() => setSources(null))
    return () => window.clearTimeout(timer)
  }, [refresh])

  const run = useCallback(
    async (action: () => Promise<Download>, success: string) => {
      try {
        const download = await action()
        setMessage({ text: `${success}: ${download.title}`, error: false })
        await refresh()
        return true
      } catch (e) {
        setMessage({ text: (e as Error).message, error: true })
        return false
      }
    },
    [refresh],
  )

  useEffect(() => {
    if (handledParams.current) {
      return
    }
    handledParams.current = true
    const incoming = params.get('magnet')
    if (params.get('shared')) {
      setMessage({ text: t('Добавлено из «Поделиться»'), error: false })
    }
    const shareError = params.get('share_error')
    if (shareError) {
      setMessage({
        text: shareError === 'no-magnet' ? t('В том, чем поделились, нет magnet-ссылки или .torrent') : tm(shareError),
        error: true,
      })
    }
    if (incoming) {
      run(() => api.addMagnet(incoming), t('Добавлено'))
    }
    if (incoming || params.get('shared') || shareError) {
      setParams({}, { replace: true })
    }
  }, [params, setParams, run])

  const submitMagnet = async (event: React.FormEvent) => {
    event.preventDefault()
    if (!magnet.trim()) {
      return
    }
    if (await run(() => api.addMagnet(magnet), t('Добавлено'))) {
      setMagnet('')
    }
  }

  const addFiles = async (files: FileList | File[]) => {
    for (const file of Array.from(files)) {
      await run(() => api.addTorrentFile(file), t('Добавлено'))
    }
  }

  const remove = async (item: Download) => {
    await api.deleteDownload(item.id)
    await refresh()
  }

  const active = items.filter((i) => i.status !== 'done' && i.status !== 'error')
  const finished = items.filter((i) => i.status === 'done' || i.status === 'error')

  return (
    <div
      className={`page ${dragging ? 'page--dragging' : ''}`}
      onDragOver={(e) => {
        e.preventDefault()
        setDragging(true)
      }}
      onDragLeave={() => setDragging(false)}
      onDrop={(e) => {
        e.preventDefault()
        setDragging(false)
        addFiles(e.dataTransfer.files)
      }}
    >
      <h1>{t('Загрузки')}</h1>

      {sources && !sources.qbittorrent.ok && (
        <p className="notice notice--error">{tf('Торрент-движок недоступен: {}', tm(sources.qbittorrent.error))}</p>
      )}

      <section className="card add-card">
        <h2>{t('Добавить с RuTracker')}</h2>
        <p className="muted">
          {t('Найди раздачу в браузере и вставь magnet-ссылку, перетащи сюда .torrent или на телефоне нажми «Поделиться» → ponos music.')}
        </p>
        <form className="add-form" onSubmit={submitMagnet}>
          <input
            className="input"
            placeholder="magnet:?xt=urn:btih:…"
            value={magnet}
            onChange={(e) => setMagnet(e.target.value)}
          />
          <button className="button button--accent" type="submit">
            <Icon name="download" /> {t('Скачать')}
          </button>
          <button className="button" type="button" onClick={() => fileInput.current?.click()}>
            .torrent
          </button>
          <input
            ref={fileInput}
            type="file"
            accept=".torrent,application/x-bittorrent"
            multiple
            hidden
            onChange={(e) => e.target.files && addFiles(e.target.files)}
          />
        </form>
        {message && <p className={`notice ${message.error ? 'notice--error' : ''}`}>{message.text}</p>}
      </section>

      {active.length > 0 && (
        <section>
          <h2>{t('Активные')}</h2>
          <div className="download-list">
            {active.map((item) => (
              <DownloadRow key={item.id} item={item} onRemove={remove} />
            ))}
          </div>
        </section>
      )}

      {finished.length > 0 && (
        <section>
          <h2>{t('Готово')}</h2>
          <div className="download-list">
            {finished.map((item) => (
              <DownloadRow key={item.id} item={item} onRemove={remove} onOpen={() => navigate('/albums')} />
            ))}
          </div>
        </section>
      )}

      {items.length === 0 && <p className="muted">{t('Пока ничего не качали.')}</p>}
    </div>
  )
}

function DownloadRow({ item, onRemove, onOpen }: { item: Download; onRemove: (item: Download) => void; onOpen?: () => void }) {
  const percent = Math.round(item.progress * 100)
  return (
    <div className={`download-row download-row--${item.status}`}>
      <div className="download-row__main">
        <div className="download-row__title" onClick={item.status === 'done' ? onOpen : undefined}>
          {item.title}
        </div>
        <div className="download-row__meta">
          <span className="tag">{SOURCE_LABELS[item.source]}</span>
          <span className={`status status--${item.status}`}>{STATUS_LABELS[item.status]}</span>
          {item.status === 'downloading' && (
            <span>
              {percent}% · {formatBytes(item.size)} · {tf('{}/с', formatBytes(item.speed))}
              {item.eta ? ` · ${tf('ещё {}', formatDuration(item.eta))}` : ''}
            </span>
          )}
          {item.status === 'queued' && item.source === 'torrent' && <span>{t('получаю метаданные…')}</span>}
          {item.status === 'error' && <span className="download-row__error">{tm(item.error)}</span>}
        </div>
        {(item.status === 'downloading' || item.status === 'queued' || item.status === 'importing') && (
          <div className="bar">
            <div className="bar__fill" style={{ width: `${percent}%` }} />
          </div>
        )}
      </div>
      <button
        className="icon-button"
        onClick={() => onRemove(item)}
        title={item.status === 'done' ? t('Убрать из списка (файлы останутся)') : t('Отменить и удалить скачанное')}
      >
        <Icon name={item.status === 'done' ? 'close' : 'trash'} size={18} />
      </button>
    </div>
  )
}
