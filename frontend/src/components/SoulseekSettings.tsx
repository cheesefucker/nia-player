import { useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { api } from '../api'
import type { SoulseekStatus } from '../api'
import { t, tf, tm } from '../i18n'

export function SoulseekSettings() {
  const [status, setStatus] = useState<SoulseekStatus | null>(null)
  const [username, setUsername] = useState('')
  const [password, setPassword] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [editing, setEditing] = useState(false)

  const load = async () => {
    try {
      const sources = await api.sourcesStatus()
      setStatus(sources.soulseek ?? null)
    } catch (e) {
      setError((e as Error).message)
    }
  }

  useEffect(() => {
    load()
  }, [])

  const connect = async (event: React.FormEvent) => {
    event.preventDefault()
    setBusy(true)
    setError(null)
    try {
      const result = await api.soulseekConnect(username, password)
      setStatus(result)
      if (result.error) {
        setError(result.error)
      } else {
        setPassword('')
        setEditing(false)
      }
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(false)
    }
  }

  const disconnect = async () => {
    setBusy(true)
    setError(null)
    try {
      setStatus(await api.soulseekDisconnect())
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(false)
    }
  }

  const online = status?.logged_in
  const showForm = !online || editing

  return (
    <section className="card">
      <h2>Soulseek</h2>

      {status && !status.ok && <p className="notice notice--error">{tf('slskd недоступен: {}', tm(status.error))}</p>}

      {status?.ok && (
        <p className="source-status">
          <span className={`dot ${online ? 'dot--ok' : 'dot--bad'}`} />
          {online ? (
            <>
              {t('Подключён как ')}<strong>{status.username}</strong>
            </>
          ) : status.username ? (
            <>{tf('Не подключён (ник {})', status.username)}</>
          ) : (
            t('Не подключён')
          )}
        </p>
      )}

      {online && !editing && (
        <div className="actions">
          <Link to="/" className="button button--accent">
            {t('Искать музыку')}
          </Link>
          <button className="button" onClick={() => setEditing(true)} disabled={busy}>
            {t('Сменить аккаунт')}
          </button>
          <button className="button" onClick={disconnect} disabled={busy}>
            {t('Отключить')}
          </button>
        </div>
      )}

      {showForm && (
        <form className="soulseek-form" onSubmit={connect}>
          <p className="muted small">
            {t('Отдельная регистрация не нужна: если такого ника ещё нет в Soulseek, аккаунт создастся при первом входе с этим паролем. Не используй пароль от других сервисов. Пароль хранится только на этом компе, в конфиге slskd.')}
          </p>
          <input
            className="input"
            placeholder={t('Ник')}
            autoComplete="username"
            value={username}
            maxLength={30}
            onChange={(e) => setUsername(e.target.value)}
          />
          <input
            className="input"
            type="password"
            placeholder={t('Пароль')}
            autoComplete="current-password"
            value={password}
            onChange={(e) => setPassword(e.target.value)}
          />
          <div className="actions actions--tight">
            <button className="button button--accent" type="submit" disabled={busy || !username.trim() || !password}>
              {busy ? t('Подключаюсь…') : t('Подключить')}
            </button>
            {editing && (
              <button className="button" type="button" onClick={() => setEditing(false)} disabled={busy}>
                {t('Отмена')}
              </button>
            )}
          </div>
        </form>
      )}

      {error && <p className="notice notice--error">{tm(error)}</p>}
    </section>
  )
}
