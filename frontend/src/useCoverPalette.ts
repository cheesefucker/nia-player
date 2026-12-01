import { useEffect, useMemo, useState } from 'react'
import type { CSSProperties } from 'react'
import { applyTheme, useTheme } from './theme'
import type { Flavor } from './theme'

const SIZE = 32
const HUE_BUCKETS = 18
const cache = new Map<string, Uint8ClampedArray | null>()

interface Hsl {
  h: number
  s: number
  l: number
}

function toHsl(r: number, g: number, b: number): Hsl {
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

function css(h: number, s: number, l: number): string {
  const clamp = (n: number) => Math.min(1, Math.max(0, n))
  return `hsl(${h.toFixed(1)} ${(clamp(s) * 100).toFixed(1)}% ${(clamp(l) * 100).toFixed(1)}%)`
}

interface Bucket {
  weight: number
  vivid: number
  x: number
  y: number
  s: number
}

function circularHue(bucket: Bucket): number {
  return (Math.atan2(bucket.y, bucket.x) * 180) / Math.PI + 360
}

function build(pixels: Uint8ClampedArray, flavor: Flavor): CSSProperties {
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
  const baseHue = circularHue(dominant) % 360
  const baseSat = dominant.weight > 0 ? dominant.s / dominant.weight : 0
  const colorful = total > 0 && vivid.vivid / total > 0.004
  const accentHue = colorful ? circularHue(vivid) % 360 : baseHue
  const accentSat = colorful ? Math.min(0.9, Math.max(0.6, vivid.s / vivid.weight)) : 0.12

  const light = flavor === 'latte'
  const tint = Math.min(0.42, baseSat * 0.6)
  const dir = light ? -1 : 1
  const base = light ? 0.94 : 0.1
  const surface = (offset: number, sat = tint) => css(baseHue, sat, base + dir * offset)

  const style: Record<string, string> = {
    '--ctp-crust': surface(-0.045),
    '--ctp-mantle': surface(-0.025),
    '--ctp-base': surface(0),
    '--ctp-surface0': surface(0.07),
    '--ctp-surface1': surface(0.12),
    '--ctp-surface2': surface(0.18, tint * 0.8),
    '--ctp-overlay0': surface(0.3, tint * 0.6),
    '--ctp-overlay1': surface(0.37, tint * 0.55),
    '--ctp-overlay2': surface(0.44, tint * 0.5),
    '--ctp-subtext0': surface(0.53, tint * 0.45),
    '--ctp-subtext1': surface(0.62, tint * 0.4),
    '--ctp-text': surface(0.72, tint * 0.35),
    '--accent': css(accentHue, accentSat, light ? 0.42 : 0.72),
    '--on-accent': light ? surface(0) : css(accentHue, accentSat * 0.6, 0.08),
  }
  return style as CSSProperties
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

export function useCoverPalette(url: string | null | undefined): CSSProperties | null {
  const [theme] = useTheme()
  const [, setLoaded] = useState<string | null>(null)

  useEffect(() => {
    if (!url || cache.has(url)) {
      return
    }
    let cancelled = false
    const image = new Image()
    image.decoding = 'async'
    image.onload = () => {
      try {
        cache.set(url, readPixels(image))
      } catch {
        cache.set(url, null)
      }
      if (!cancelled) {
        setLoaded(url)
      }
    }
    image.onerror = () => {
      cache.set(url, null)
    }
    image.src = url
    return () => {
      cancelled = true
    }
  }, [url])

  const pixels = url ? cache.get(url) : null
  const palette = useMemo(() => (pixels ? build(pixels, theme.flavor) : null), [pixels, theme.flavor])

  useEffect(() => {
    if (!palette) {
      return
    }
    const root = document.documentElement
    for (const [name, color] of Object.entries(palette)) {
      root.style.setProperty(name, String(color))
    }
    document.querySelector('meta[name="theme-color"]')?.setAttribute('content', String(palette['--ctp-mantle' as keyof CSSProperties]))
    return () => {
      applyTheme(theme)
    }
  }, [palette, theme])

  return palette
}
