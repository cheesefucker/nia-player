import { setStylizedCovers, useStylizedCovers } from '../preferences'
import { LANGUAGES, languageSetting, setLanguageSetting, t } from '../i18n'

export function AppearanceSettings() {
  const stylized = useStylizedCovers()
  const current = languageSetting()
  const choices = [{ code: '', name: t('Как в системе') }, ...LANGUAGES]
  return (
    <section className="card">
      <h2>{t('Внешний вид')}</h2>
      <label className="setting-toggle">
        <span className="setting-toggle__text">
          <strong>{t('Стилизованные обложки')}</strong>
          <span className="muted small">{t('Векторные версии на главной, в альбомах и артистах. Оригинал — при наведении.')}</span>
        </span>
        <input type="checkbox" className="switch" checked={stylized} onChange={(event) => setStylizedCovers(event.target.checked)} />
      </label>
      <div className="setting-toggle__text">
        <strong>{t('Язык')}</strong>
      </div>
      <div className="chips">
        {choices.map((choice) => (
          <button
            key={choice.code}
            className={`chip ${current === choice.code ? 'chip--active' : ''}`}
            onClick={() => current !== choice.code && setLanguageSetting(choice.code)}
          >
            {choice.name}
          </button>
        ))}
      </div>
    </section>
  )
}
