import { useEffect, useState } from 'react'
import { api } from '../api'
import { InstallSection } from '../components/InstallBanner'
import { MusicBrainzSettings } from '../components/MusicBrainzSettings'
import { SoulseekSettings } from '../components/SoulseekSettings'
import type { ScanStatus, SourcesStatus } from '../api'
import { AppearanceSettings } from '../components/AppearanceSettings'

export function SettingsPage() {
  const [status, setStatus] = useState<ScanStatus | null>(null)
  const [sources, setSources] = useState<SourcesStatus | null>(null)

  useEffect(() => {
    api.sourcesStatus().then(setSources).catch(() => setSources(null))
  }, [])

  useEffect(() => {
    let timer = 0
    const poll = async () => {
      const next = await api.scanStatus()
      setStatus(next)
      timer = window.setTimeout(poll, next.running ? 700 : 5000)
    }
    poll()
    return () => window.clearTimeout(timer)
  }, [])

  const start = async (full: boolean) => {
    await api.startScan(full)
    setStatus(await api.scanStatus())
  }

  return (
    <div className="page">
      <h1>Настройки</h1>
      <AppearanceSettings />
      <section className="card">
        <h2>Библиотека</h2>
        <div className="actions">
          <button className="button button--accent" disabled={status?.running} onClick={() => start(false)}>
            Пересканировать
          </button>
          <button className="button" disabled={status?.running} onClick={() => start(true)}>
            Полное пересканирование
          </button>
        </div>
        {status && (
          <div className="scan-status">
            {status.running ? (
              <p>Сканирую… {status.processed} / {status.total} папок</p>
            ) : status.finished_at ? (
              <p className="muted">
                Последний скан: {new Date(status.finished_at * 1000).toLocaleString()} · добавлено {status.added}, обновлено{' '}
                {status.updated}, удалено {status.removed}
              </p>
            ) : null}
            {status.errors.length > 0 && (
              <details>
                <summary>Ошибки ({status.errors.length})</summary>
                <pre>{status.errors.join('\n')}</pre>
              </details>
            )}
          </div>
        )}
      </section>

      <MusicBrainzSettings />

      <SoulseekSettings />

      <InstallSection />

      <section className="card">
        <h2>qBittorrent</h2>
        {!sources && <p className="muted">Проверяю…</p>}
        {sources && (
          <ul className="source-list">
            <li>
              <span className={`dot ${sources.qbittorrent.ok ? 'dot--ok' : 'dot--bad'}`} />
              qBittorrent{' '}
              <span className="muted">{sources.qbittorrent.ok ? sources.qbittorrent.version : sources.qbittorrent.error}</span>
            </li>
          </ul>
        )}
      </section>
    </div>
  )
}
