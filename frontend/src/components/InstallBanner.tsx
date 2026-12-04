import { useState } from 'react'
import { useInstall } from '../install'
import { Icon } from './Icon'
import { t, tf } from '../i18n'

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
        <strong>{t('ponos music как приложение')}</strong>
        <span>{t('Иконка на рабочем столе, без адресной строки')}</span>
      </div>
      <button className="button button--accent" onClick={install}>
        {t('Установить')}
      </button>
      <button className="icon-button" onClick={close} aria-label={t('Скрыть')}>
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
    setResult(accepted ? t('Установлено — ищи иконку ponos music на рабочем столе') : t('Установка отменена'))
  }

  return (
    <section className="card">
      <h2>{t('Приложение')}</h2>
      {standalone && <p className="muted">{t('ponos music уже открыт как приложение.')}</p>}
      {!standalone && canInstall && (
        <button className="button button--accent" onClick={run}>
          <Icon name="download" /> {t('Установить приложение')}
        </button>
      )}
      {!standalone && !canInstall && (
        <div className="muted small">
          <p>{tf('Кнопка установки появляется, когда ponos music открыт в Chrome по адресу {}.', 'https://bayraktar.tail784dec.ts.net:8444')}</p>
          <p>
            {t('Если её нет: меню Chrome «⋮» → «Установить приложение». На Xiaomi/Poco, если иконка не появилась: Настройки → Приложения → Chrome → Другие разрешения → «Ярлыки на рабочем столе» → Разрешить.')}
          </p>
        </div>
      )}
      {result && <p className="notice">{result}</p>}
    </section>
  )
}
