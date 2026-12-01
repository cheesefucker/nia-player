import { ACCENTS, FLAVOR_LABELS, PALETTES, useTheme } from '../theme'
import type { Flavor } from '../theme'

const FLAVORS: Flavor[] = ['latte', 'frappe', 'macchiato', 'mocha']

export function ThemeSettings() {
  const [theme, setTheme] = useTheme()

  return (
    <section className="card">
      <h2>Оформление · Catppuccin</h2>
      <div className="theme-flavors">
        {FLAVORS.map((flavor) => {
          const palette = PALETTES[flavor]
          return (
            <button
              key={flavor}
              className={`theme-flavor ${theme.flavor === flavor ? 'theme-flavor--active' : ''}`}
              onClick={() => setTheme({ ...theme, flavor })}
            >
              <span className="theme-flavor__preview">
                <span style={{ background: palette.crust }} />
                <span style={{ background: palette.base }} />
                <span style={{ background: palette.surface0 }} />
                <span style={{ background: palette[theme.accent] }} />
              </span>
              <span className="theme-flavor__name">{FLAVOR_LABELS[flavor]}</span>
            </button>
          )
        })}
      </div>
      <div className="theme-accents">
        {ACCENTS.map((accent) => (
          <button
            key={accent}
            className={`theme-accent ${theme.accent === accent ? 'theme-accent--active' : ''}`}
            style={{ background: PALETTES[theme.flavor][accent] }}
            onClick={() => setTheme({ ...theme, accent })}
            aria-label={accent}
            title={accent}
          />
        ))}
      </div>
    </section>
  )
}
