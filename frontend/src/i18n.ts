import strings from '../../i18n/strings.tsv?raw'

export type Lang = 'ru' | 'en' | 'es' | 'ky'

export const LANGUAGES: { code: Lang; name: string }[] = [
  { code: 'ru', name: 'Русский' },
  { code: 'en', name: 'English' },
  { code: 'es', name: 'Español' },
  { code: 'ky', name: 'Кыргызча' },
]

const STORAGE_KEY = 'ponos.language'
const COLUMNS: Lang[] = ['ru', 'en', 'es', 'ky']

function parseLang(code: string | null | undefined): Lang | null {
  const lower = (code ?? '').trim().toLowerCase()
  return COLUMNS.find((lang) => lower === lang || lower.startsWith(`${lang}-`) || lower.startsWith(`${lang}_`)) ?? null
}

function systemLanguage(): Lang {
  for (const code of navigator.languages ?? [navigator.language]) {
    const lang = parseLang(code)
    if (lang) {
      return lang
    }
  }
  return 'en'
}

/** The saved choice: a language code, or empty for the browser language. */
export function languageSetting(): string {
  return localStorage.getItem(STORAGE_KEY) ?? ''
}

export function setLanguageSetting(code: string): void {
  if (code) {
    localStorage.setItem(STORAGE_KEY, code)
  } else {
    localStorage.removeItem(STORAGE_KEY)
  }
  window.location.reload()
}

export const language: Lang = parseLang(languageSetting()) ?? systemLanguage()
document.documentElement.lang = language

const column = new Map<string, string>()
const templates: string[] = []
const index = COLUMNS.indexOf(language)
for (const line of strings.split('\n').slice(1)) {
  if (!line.trim() || line.startsWith('#')) {
    continue
  }
  const fields = line.split('\t').map((field) => field.replaceAll('\\n', '\n').replaceAll('\\t', '\t'))
  const key = fields[0]
  const text = fields[1 + index]
  if (text) {
    column.set(key, text)
  }
  if (key.includes('{}') && key.replaceAll('{}', '').length >= 6) {
    templates.push(key)
  }
}
templates.sort((a, b) => b.replaceAll('{}', '').length - a.replaceAll('{}', '').length)

function lookup(key: string): string {
  return column.get(key) ?? key
}

function fill(text: string, values: unknown[]): string {
  let at = 0
  return text.replace(/\{\}/g, () => String(values[at++] ?? ''))
}

/** Translates a fixed interface string; the Russian text is the key. */
export function t(key: string): string {
  return lookup(key).split('|')[0]
}

/** Translates a template and fills its `{}` slots in order. */
export function tf(key: string, ...values: unknown[]): string {
  return fill(t(key), values)
}

function pluralForm(count: number): number {
  if (language === 'ru') {
    const mod10 = count % 10
    const mod100 = count % 100
    if (mod10 === 1 && mod100 !== 11) {
      return 0
    }
    return mod10 >= 2 && mod10 <= 4 && (mod100 < 12 || mod100 > 14) ? 1 : 2
  }
  if (language === 'ky') {
    return 0
  }
  return count === 1 ? 0 : 1
}

/** Translates a counted phrase: the catalog holds `|`-separated plural forms. */
export function tn(key: string, count: number): string {
  const forms = lookup(key).split('|')
  return fill(forms[Math.min(pluralForm(count), forms.length - 1)], [count])
}

function matchTemplate(key: string, message: string): string[] | null {
  const parts = key.split('{}')
  if (!message.startsWith(parts[0]) || !message.endsWith(parts[parts.length - 1])) {
    return null
  }
  let rest = message.slice(parts[0].length, message.length - parts[parts.length - 1].length)
  const values: string[] = []
  for (const part of parts.slice(1, -1)) {
    const at = rest.indexOf(part)
    if (at < 0) {
      return null
    }
    values.push(rest.slice(0, at))
    rest = rest.slice(at + part.length)
  }
  values.push(rest)
  return values.some((value) => !value) ? null : values
}

/** Translates a message produced by the server, matching catalog templates when it carries values. */
export function tm(message: string | null | undefined): string {
  if (!message) {
    return ''
  }
  const exact = column.get(message)
  if (exact) {
    return exact.split('|')[0]
  }
  if (language === 'ru') {
    return message
  }
  for (const key of templates) {
    const values = matchTemplate(key, message)
    const text = column.get(key)
    if (values && text) {
      return fill(text, values.map(tm))
    }
  }
  return message
}
