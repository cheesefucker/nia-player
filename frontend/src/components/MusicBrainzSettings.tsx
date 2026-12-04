import { useEffect, useState } from 'react'
import { api } from '../api'
import type { MbStatus } from '../api'
import { t, tf } from '../i18n'

export function MusicBrainzSettings() {
  const [status, setStatus] = useState<MbStatus | null>(null)

  useEffect(() => {
    let timer = 0
    const poll = async () => {
      try {
        const next = await api.musicbrainzStatus()
        setStatus(next)
        timer = window.setTimeout(poll, next.running ? 1500 : 10000)
      } catch {
        timer = window.setTimeout(poll, 10000)
      }
    }
    poll()
    return () => window.clearTimeout(timer)
  }, [])

  const sync = async (force: boolean) => {
    await api.musicbrainzSync(force)
    setStatus(await api.musicbrainzStatus())
  }

  return (
    <section className="card">
      <h2>MusicBrainz</h2>
      <p className="muted small">
        {t('Сверка альбомов с открытой музыкальной базой: канонические имена артистов, точный состав совместных релизов и группировка изданий. В MusicBrainz отправляются только названия альбомов и имена артистов.')}
      </p>
      {status && (
        <p>
          {status.running
            ? tf('Сверяю… {} из {}', status.processed, status.total)
            : tf('Сверено {} из {} альбомов, найдено в базе {}', status.checked, status.albums, status.matched)}
        </p>
      )}
      <div className="actions actions--tight">
        <button className="button button--accent" onClick={() => sync(false)} disabled={status?.running}>
          {t('Сверить новые')}
        </button>
        <button className="button" onClick={() => sync(true)} disabled={status?.running}>
          {t('Перепроверить ненайденные')}
        </button>
      </div>
      {status && status.errors.length > 0 && (
        <details>
          <summary className="muted small">{tf('Ошибки ({})', status.errors.length)}</summary>
          <pre className="small muted">{status.errors.join('\n')}</pre>
        </details>
      )}
    </section>
  )
}
