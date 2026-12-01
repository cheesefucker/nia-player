import { useState } from 'react'
import { useInstall } from '../install'
import { Icon } from './Icon'

const DISMISS_KEY = 'ponos.install-dismissed'

export function InstallBanner() {
  const { canInstall, standalone, install } = useInstall()
  const [dismissed, setDismissed] = useState(() => localStorage.getItem(DISMISS_KEY) === '1')

  if (!canInstall || standalone || dismissed) {
    return null
  }

  const close = () => {
    localStorage.setItem(DISMISS_KEY, '1')
    setDismissed(true)
  }

  return (
    <div className="install-banner">
      <img src="/icon-192.png" alt="" className="install-banner__icon" />
      <div className="install-banner__text">
        <strong>ponos music как приложение</strong>
        <span>Иконка на рабочем столе, без адресной строки</span>
      </div>
      <button className="button button--accent" onClick={install}>
        Установить
      </button>
      <button className="icon-button" onClick={close} aria-label="Скрыть">
        <Icon name="close" size={18} />
      </button>
    </div>
  )
}

export function InstallSection() {
  const { canInstall, standalone, install } = useInstall()
  const [result, setResult] = useState<string | null>(null)

  const run = async () => {
    const accepted = await install()
    setResult(accepted ? 'Установлено — ищи иконку ponos music на рабочем столе' : 'Установка отменена')
  }

  return (
    <section className="card">
      <h2>Приложение</h2>
      {standalone && <p className="muted">ponos music уже открыт как приложение.</p>}
      {!standalone && canInstall && (
        <button className="button button--accent" onClick={run}>
          <Icon name="download" /> Установить приложение
        </button>
      )}
      {!standalone && !canInstall && (
        <div className="muted small">
          <p>Кнопка установки появляется, когда ponos music открыт в Chrome по адресу https://bayraktar.tail784dec.ts.net:8444.</p>
          <p>
            Если её нет: меню Chrome «⋮» → «Установить приложение». На Xiaomi/Poco, если иконка не появилась: Настройки →
            Приложения → Chrome → Другие разрешения → «Ярлыки на рабочем столе» → Разрешить.
          </p>
        </div>
      )}
      {result && <p className="notice">{result}</p>}
    </section>
  )
}
