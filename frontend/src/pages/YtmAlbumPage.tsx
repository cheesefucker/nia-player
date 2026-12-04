import { useEffect, useState } from 'react'
import { Link, useParams } from 'react-router-dom'
import { api, formatLongDuration, remoteImage } from '../api'
import type { Download } from '../api'
import { Cover } from '../components/Cover'
import { Icon } from '../components/Icon'
import { TrackList } from '../components/TrackList'
import { usePlayer } from '../player/PlayerContext'
import { TYPE_LABELS } from '../components/Ytm'
import { THEME_PRIORITY, useCoverTheme } from '../coverTheme'
import { useFetch } from '../useFetch'
import { t, tf, tn, tm } from '../i18n'

function useAlbumDownload(browseId: string): [Download | null, () => void] {
  const [download, setDownload] = useState<Download | null>(null)
  const [tick, setTick] = useState(0)

  useEffect(() => {
    let timer = 0
    let cancelled = false
    const poll = async () => {
      try {
        const items = await api.downloads()
        const found = items.find((d) => d.source === 'youtube' && d.ref === `album:${browseId}`) ?? null
        if (!cancelled) {
          setDownload(found)
        }
        if (found && (found.status === 'queued' || found.status === 'downloading')) {
          timer = window.setTimeout(poll, 1500)
        }
      } catch {
        // ignore
      }
    }
    poll()
    return () => {
      cancelled = true
      window.clearTimeout(timer)
    }
  }, [browseId, tick])

  return [download, () => setTick((t) => t + 1)]
}

export function YtmAlbumPage() {
  const { id = '' } = useParams()
  const { playTracks, addToQueue } = usePlayer()
  const album = useFetch(() => api.ytmAlbum(id), [id])
  const [download, refresh] = useAlbumDownload(id)
  const [error, setError] = useState<string | null>(null)
  useCoverTheme(album.data?.thumbnail ? remoteImage(album.data.thumbnail) : null, THEME_PRIORITY.page)

  if (album.error) {
    return <div className="page notice notice--error">{album.error}</div>
  }
  if (!album.data) {
    return <div className="page muted">{t('Загружаю из YouTube Music…')}</div>
  }
  const data = album.data
  const allLocal = data.tracks.length > 0 && data.local_count === data.tracks.length
  const downloading = download && (download.status === 'queued' || download.status === 'downloading')

  const startDownload = async () => {
    setError(null)
    try {
      await api.ytmAlbumDownload(id)
      refresh()
    } catch (e) {
      setError((e as Error).message)
    }
  }

  let downloadLabel = t('Скачать альбом')
  if (downloading) {
    downloadLabel = tf('Качаю… {}%', Math.round((download.progress ?? 0) * 100))
  } else if (download?.status === 'done') {
    downloadLabel = t('Скачан')
  } else if (download?.status === 'error') {
    downloadLabel = t('Докачать')
  }

  return (
    <div className="page">
      <header className="detail-header">
        <Cover src={remoteImage(data.thumbnail)} title={data.title} className="detail-header__cover" />
        <div className="detail-header__meta">
          <span className="eyebrow">{(data.type && TYPE_LABELS[data.type]) || data.type || t('Альбом')} · YouTube Music</span>
          <h1>{data.title}</h1>
          <p>
            {data.artist_browse_id ? (
              <Link to={`/ytm/artist/${data.artist_browse_id}`} className="strong-link">{data.artist}</Link>
            ) : (
              <span className="strong-link">{data.artist}</span>
            )}
            {data.year ? ` · ${data.year}` : ''} · {tn('{} треков', data.tracks.length)}
            {data.duration ? ` · ${formatLongDuration(data.duration)}` : ''}
          </p>
          {data.local_count > 0 && (
            <p className="ytm-local">
              <Icon name="check" size={16} /> {allLocal ? t('Весь альбом уже есть в библиотеке') : tf('В библиотеке {} из {}', data.local_count, data.tracks.length)}
            </p>
          )}
          <div className="actions">
            <button className="button button--accent" onClick={() => playTracks(data.tracks)}>
              <Icon name="play" /> {t('Играть')}
            </button>
            {!allLocal && (
              <button
                className={`button ${download?.status === 'done' ? '' : 'button--outline-accent'}`}
                onClick={startDownload}
                disabled={!!downloading || download?.status === 'done'}
              >
                <Icon name={download?.status === 'done' ? 'check' : 'download'} /> {downloadLabel}
              </button>
            )}
            <button className="button" onClick={() => addToQueue(data.tracks)}>
              <Icon name="plus" /> {t('В очередь')}
            </button>
          </div>
          {downloading && (
            <div className="bar ytm-bar">
              <div className="bar__fill" style={{ width: `${Math.round((download.progress ?? 0) * 100)}%` }} />
            </div>
          )}
          {download?.status === 'error' && download.error && <p className="notice notice--error">{tm(download.error)}</p>}
          {error && <p className="notice notice--error">{error}</p>}
          {!allLocal && (
            <p className="muted small">
              {t('С YouTube качество Opus ~130 кбит/с. Lossless лучше искать в Soulseek или на RuTracker.')}
            </p>
          )}
        </div>
      </header>
      <TrackList tracks={data.tracks} />
    </div>
  )
}
