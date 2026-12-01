import { useEffect, useState } from 'react'

export type Flavor = 'latte' | 'frappe' | 'macchiato' | 'mocha'

export const ACCENTS = [
  'rosewater',
  'flamingo',
  'pink',
  'mauve',
  'red',
  'maroon',
  'peach',
  'yellow',
  'green',
  'teal',
  'sky',
  'sapphire',
  'blue',
  'lavender',
] as const

export type Accent = (typeof ACCENTS)[number]

type Palette = Record<
  | Accent
  | 'text'
  | 'subtext1'
  | 'subtext0'
  | 'overlay2'
  | 'overlay1'
  | 'overlay0'
  | 'surface2'
  | 'surface1'
  | 'surface0'
  | 'base'
  | 'mantle'
  | 'crust',
  string
>

export const PALETTES: Record<Flavor, Palette> = {
  latte: {
    rosewater: '#dc8a78', flamingo: '#dd7878', pink: '#ea76cb', mauve: '#8839ef', red: '#d20f39', maroon: '#e64553',
    peach: '#fe640b', yellow: '#df8e1d', green: '#40a02b', teal: '#179299', sky: '#04a5e5', sapphire: '#209fb5',
    blue: '#1e66f5', lavender: '#7287fd', text: '#4c4f69', subtext1: '#5c5f77', subtext0: '#6c6f85',
    overlay2: '#7c7f93', overlay1: '#8c8fa1', overlay0: '#9ca0b0', surface2: '#acb0be', surface1: '#bcc0cc',
    surface0: '#ccd0da', base: '#eff1f5', mantle: '#e6e9ef', crust: '#dce0e8',
  },
  frappe: {
    rosewater: '#f2d5cf', flamingo: '#eebebe', pink: '#f4b8e4', mauve: '#ca9ee6', red: '#e78284', maroon: '#ea999c',
    peach: '#ef9f76', yellow: '#e5c890', green: '#a6d189', teal: '#81c8be', sky: '#99d1db', sapphire: '#85c1dc',
    blue: '#8caaee', lavender: '#babbf1', text: '#c6d0f5', subtext1: '#b5bfe2', subtext0: '#a5adce',
    overlay2: '#949cbb', overlay1: '#838ba7', overlay0: '#737994', surface2: '#626880', surface1: '#51576d',
    surface0: '#414559', base: '#303446', mantle: '#292c3c', crust: '#232634',
  },
  macchiato: {
    rosewater: '#f4dbd6', flamingo: '#f0c6c6', pink: '#f5bde6', mauve: '#c6a0f6', red: '#ed8796', maroon: '#ee99a0',
    peach: '#f5a97f', yellow: '#eed49f', green: '#a6da95', teal: '#8bd5ca', sky: '#91d7e3', sapphire: '#7dc4e4',
    blue: '#8aadf4', lavender: '#b7bdf8', text: '#cad3f5', subtext1: '#b8c0e0', subtext0: '#a5adcb',
    overlay2: '#939ab7', overlay1: '#8087a2', overlay0: '#6e738d', surface2: '#5b6078', surface1: '#494d64',
    surface0: '#363a4f', base: '#24273a', mantle: '#1e2030', crust: '#181926',
  },
  mocha: {
    rosewater: '#f5e0dc', flamingo: '#f2cdcd', pink: '#f5c2e7', mauve: '#cba6f7', red: '#f38ba8', maroon: '#eba0ac',
    peach: '#fab387', yellow: '#f9e2af', green: '#a6e3a1', teal: '#94e2d5', sky: '#89dceb', sapphire: '#74c7ec',
    blue: '#89b4fa', lavender: '#b4befe', text: '#cdd6f4', subtext1: '#bac2de', subtext0: '#a6adc8',
    overlay2: '#9399b2', overlay1: '#7f849c', overlay0: '#6c7086', surface2: '#585b70', surface1: '#45475a',
    surface0: '#313244', base: '#1e1e2e', mantle: '#181825', crust: '#11111b',
  },
}

export const FLAVOR_LABELS: Record<Flavor, string> = {
  latte: 'Latte',
  frappe: 'Frappé',
  macchiato: 'Macchiato',
  mocha: 'Mocha',
}

export interface Theme {
  flavor: Flavor
  accent: Accent
}

const STORAGE_KEY = 'ponos.theme'
const DEFAULT_THEME: Theme = { flavor: 'mocha', accent: 'mauve' }
const listeners = new Set<(theme: Theme) => void>()

function load(): Theme {
  try {
    const stored = JSON.parse(localStorage.getItem(STORAGE_KEY) ?? '{}') as Partial<Theme>
    return {
      flavor: stored.flavor && stored.flavor in PALETTES ? stored.flavor : DEFAULT_THEME.flavor,
      accent: stored.accent && (ACCENTS as readonly string[]).includes(stored.accent) ? stored.accent : DEFAULT_THEME.accent,
    }
  } catch {
    return DEFAULT_THEME
  }
}

let current = load()

export function applyTheme(theme: Theme): void {
  const palette = PALETTES[theme.flavor]
  const root = document.documentElement
  for (const [name, color] of Object.entries(palette)) {
    root.style.setProperty(`--ctp-${name}`, color)
  }
  root.style.setProperty('--accent', palette[theme.accent])
  root.style.setProperty('--on-accent', theme.flavor === 'latte' ? palette.base : palette.crust)
  root.dataset.flavor = theme.flavor
  root.style.colorScheme = theme.flavor === 'latte' ? 'light' : 'dark'
  document.querySelector('meta[name="theme-color"]')?.setAttribute('content', palette.mantle)
}

export function setTheme(theme: Theme): void {
  current = theme
  localStorage.setItem(STORAGE_KEY, JSON.stringify(theme))
  applyTheme(theme)
  listeners.forEach((listener) => listener(theme))
}

export function useTheme(): [Theme, (theme: Theme) => void] {
  const [theme, setState] = useState(current)

  useEffect(() => {
    listeners.add(setState)
    return () => {
      listeners.delete(setState)
    }
  }, [])

  return [theme, setTheme]
}

applyTheme(current)
