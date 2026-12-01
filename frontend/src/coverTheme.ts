import { useEffect, useSyncExternalStore } from 'react'

const SIZE = 32
const HUE_BUCKETS = 18
const TRANSITION = '0.7s ease'

export const COVER_SEPARATOR = '\n'
export const NEUTRAL_THEME = 'neutral:'

export const THEME_PRIORITY = {
  playing: 0,
  page: 1,
  nowPlaying: 2,
} as const

interface Seed {
  baseHue: number
  baseSat: number
  accentHue: number
  accentSat: number
}

interface Bucket {
  weight: number
  vivid: number
  x: number
  y: number
  s: number
}

interface ThemeRequest {
  url: string
  priority: number
  order: number
}

type Palette = Record<string, string>

const DEFAULT_SEED: Seed = { baseHue: 250, baseSat: 0.12, accentHue: 265, accentSat: 0.7 }
const pixelCache = new Map<string, Uint8ClampedArray | null>()
const requests = new Map<number, ThemeRequest>()
const listeners = new Set<() => void>()
let counter = 0

export function toHsl(r: number, g: number, b: number): { h: number; s: number; l: number } {
  const rn = r / 255
  const gn = g / 255
  const bn = b / 255
  const max = Math.max(rn, gn, bn)
  const min = Math.min(rn, gn, bn)
  const l = (max + min) / 2
  const d = max - min
  if (d === 0) {
    return { h: 0, s: 0, l }
  }
  const s = d / (1 - Math.abs(2 * l - 1))
  let h: number
  if (max === rn) {
    h = ((gn - bn) / d) % 6
  } else if (max === gn) {
    h = (bn - rn) / d + 2
  } else {
    h = (rn - gn) / d + 4
  }
  return { h: (h * 60 + 360) % 360, s, l }
}

export function hsl(h: number, s: number, l: number): string {
  const clamp = (n: number) => Math.min(1, Math.max(0, n))
  return `hsl(${h.toFixed(1)} ${(clamp(s) * 100).toFixed(1)}% ${(clamp(l) * 100).toFixed(1)}%)`
}

function circularHue(bucket: Bucket): number {
  return ((Math.atan2(bucket.y, bucket.x) * 180) / Math.PI + 360) % 360
}

function seedFromPixels(pixels: Uint8ClampedArray): Seed {
  const buckets: Bucket[] = Array.from({ length: HUE_BUCKETS }, () => ({ weight: 0, vivid: 0, x: 0, y: 0, s: 0 }))
  let total = 0
  for (let i = 0; i < pixels.length; i += 4) {
    if (pixels[i + 3] < 128) {
      continue
    }
    const color = toHsl(pixels[i], pixels[i + 1], pixels[i + 2])
    const chroma = color.s * (1 - Math.abs(2 * color.l - 1))
    const bucket = buckets[Math.floor(color.h / (360 / HUE_BUCKETS)) % HUE_BUCKETS]
    const radians = (color.h * Math.PI) / 180
    const weight = 0.15 + chroma
    bucket.weight += weight
    bucket.vivid += chroma * chroma * (1 - Math.abs(color.l - 0.55))
    bucket.x += Math.cos(radians) * weight
    bucket.y += Math.sin(radians) * weight
    bucket.s += color.s * weight
    total += 1
  }
  const dominant = buckets.reduce((best, bucket) => (bucket.weight > best.weight ? bucket : best))
  const vivid = buckets.reduce((best, bucket) => (bucket.vivid > best.vivid ? bucket : best))
  const baseHue = circularHue(dominant)
  const baseSat = dominant.weight > 0 ? dominant.s / dominant.weight : 0
  const colorful = total > 0 && vivid.vivid / total > 0.004
  return {
    baseHue,
    baseSat,
    accentHue: colorful ? circularHue(vivid) : baseHue,
    accentSat: colorful ? Math.min(0.9, Math.max(0.6, vivid.s / vivid.weight)) : 0.12,
  }
}

function buildPalette(seed: Seed): Palette {
  const tint = Math.min(0.42, seed.baseSat * 0.6)
  const base = 0.1
  const surface = (offset: number, sat = tint) => hsl(seed.baseHue, sat, base + offset)
  return {
    '--pal-crust': surface(-0.045),
    '--pal-mantle': surface(-0.025),
    '--pal-base': surface(0),
    '--pal-surface0': surface(0.07),
    '--pal-surface1': surface(0.12),
    '--pal-surface2': surface(0.18, tint * 0.8),
    '--pal-overlay0': surface(0.3, tint * 0.6),
    '--pal-overlay1': surface(0.37, tint * 0.55),
    '--pal-overlay2': surface(0.44, tint * 0.5),
    '--pal-subtext0': surface(0.53, tint * 0.45),
    '--pal-subtext1': surface(0.62, tint * 0.4),
    '--pal-text': surface(0.72, tint * 0.35),
    '--accent': hsl(seed.accentHue, seed.accentSat, 0.72),
    '--on-accent': hsl(seed.accentHue, seed.accentSat * 0.6, 0.08),
  }
}

function readPixels(image: HTMLImageElement): Uint8ClampedArray | null {
  const canvas = document.createElement('canvas')
  canvas.width = SIZE
  canvas.height = SIZE
  const context = canvas.getContext('2d', { willReadFrequently: true })
  if (!context) {
    return null
  }
  context.drawImage(image, 0, 0, SIZE, SIZE)
  return context.getImageData(0, 0, SIZE, SIZE).data
}

export function loadPixels(url: string): Promise<Uint8ClampedArray | null> {
  if (pixelCache.has(url)) {
    return Promise.resolve(pixelCache.get(url) ?? null)
  }
  return new Promise((resolve) => {
    const image = new Image()
    image.decoding = 'async'
    image.onload = () => {
      let pixels: Uint8ClampedArray | null = null
      try {
        pixels = readPixels(image)
      } catch {
        pixels = null
      }
      pixelCache.set(url, pixels)
      resolve(pixels)
    }
    image.onerror = () => {
      pixelCache.set(url, null)
      resolve(null)
    }
    image.src = url
  })
}

function toHex(color: string): string {
  const match = color.match(/hsl\(([\d.]+) ([\d.]+)% ([\d.]+)%\)/)
  if (!match) {
    return color
  }
  const h = Number(match[1])
  const s = Number(match[2]) / 100
  const l = Number(match[3]) / 100
  const k = (n: number) => (n + h / 30) % 12
  const a = s * Math.min(l, 1 - l)
  const channel = (n: number) => Math.round((l - a * Math.max(-1, Math.min(k(n) - 3, 9 - k(n), 1))) * 255)
  return `#${[0, 8, 4].map((n) => channel(n).toString(16).padStart(2, '0')).join('')}`
}

function applyPalette(palette: Palette): void {
  const root = document.documentElement
  for (const [name, color] of Object.entries(palette)) {
    root.style.setProperty(name, color)
  }
  document.querySelector('meta[name="theme-color"]')?.setAttribute('content', toHex(palette['--pal-mantle']))
}

function registerProperties(palette: Palette): void {
  const names = Object.keys(palette)
  if (typeof CSS !== 'undefined' && 'registerProperty' in CSS) {
    for (const name of names) {
      try {
        CSS.registerProperty({ name, syntax: '<color>', inherits: true, initialValue: palette[name] })
      } catch {
        break
      }
    }
  }
  document.documentElement.style.transition = names.map((name) => `${name} ${TRANSITION}`).join(', ')
}

function notify(): void {
  listeners.forEach((listener) => listener())
}

function subscribe(listener: () => void): () => void {
  listeners.add(listener)
  return () => {
    listeners.delete(listener)
  }
}

function activeUrl(): string | null {
  let best: ThemeRequest | null = null
  for (const request of requests.values()) {
    if (!best || request.priority > best.priority || (request.priority === best.priority && request.order > best.order)) {
      best = request
    }
  }
  return best?.url ?? null
}

export function useCoverTheme(url: string | null | undefined, priority: number): void {
  useEffect(() => {
    if (!url) {
      return
    }
    counter += 1
    const id = counter
    requests.set(id, { url, priority, order: id })
    notify()
    return () => {
      requests.delete(id)
      notify()
    }
  }, [url, priority])
}

export function useCoverThemeRoot(): void {
  const url = useSyncExternalStore(subscribe, activeUrl)

  useEffect(() => {
    if (!url || url === NEUTRAL_THEME) {
      applyPalette(buildPalette(DEFAULT_SEED))
      return
    }
    let cancelled = false
    Promise.all(url.split(COVER_SEPARATOR).map(loadPixels)).then((results) => {
      const loaded = results.filter((pixels): pixels is Uint8ClampedArray => pixels !== null)
      if (cancelled) {
        return
      }
      if (loaded.length === 0) {
        applyPalette(buildPalette(DEFAULT_SEED))
        return
      }
      const merged = new Uint8ClampedArray(loaded.reduce((sum, pixels) => sum + pixels.length, 0))
      let offset = 0
      for (const pixels of loaded) {
        merged.set(pixels, offset)
        offset += pixels.length
      }
      applyPalette(buildPalette(seedFromPixels(merged)))
    })
    return () => {
      cancelled = true
    }
  }, [url])
}

const initial = buildPalette(DEFAULT_SEED)
registerProperties(initial)
applyPalette(initial)
