import { setStylizedCovers, useStylizedCovers } from '../preferences'

export function AppearanceSettings() {
  const stylized = useStylizedCovers()
  return (
    <section className="card">
      <h2>Внешний вид</h2>
      <label className="setting-toggle">
        <span className="setting-toggle__text">
          <strong>Стилизованные обложки</strong>
          <span className="muted small">Векторные версии на главной, в альбомах и артистах. Оригинал — при наведении.</span>
        </span>
        <input type="checkbox" className="switch" checked={stylized} onChange={(event) => setStylizedCovers(event.target.checked)} />
      </label>
    </section>
  )
}
