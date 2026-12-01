import { useContext, useEffect, useMemo } from 'react'
import type { CoverLines, Rgb } from '../coverLines'
import { displayColor, useCoverLines } from '../coverLines'
import { CoverRemapContext, matchClusters } from '../coverRemap'
import { hsl, toHsl } from '../color'
import { installDissolve } from '../dissolve'
import { useStylizedCovers } from '../preferences'

const FALLBACK = '#8c8c8c'
const STROKE_TIERS: Record<number, { width: number; opacity: number }> = {
  1: { width: 1, opacity: 0.75 },
  2: { width: 1.5, opacity: 1 },
}
const images = new Map<string, { url: string; users: number }>()

installDissolve()

function buildSvg(lines: CoverLines, target: Rgb[]): string {
  const mapping = matchClusters(lines.centers, lines.weights, target)
  const background = target[mapping[lines.dominant]]
  const { h, s } = toHsl(background[0], background[1], background[2])
  const fills = lines.centers.map((_, i) => displayColor(target[mapping[i]], [0.3, 0.55]) ?? FALLBACK)
  const strokes = lines.centers.map((_, i) => displayColor(target[mapping[i]], [0.62, 0.82]) ?? FALLBACK)
  const shapes = lines.shapes.map((shape) => `<path d="${shape.d}" fill="${fills[shape.cluster]}" fill-rule="evenodd"/>`).join('')
  const outlines = lines.strokes
    .filter((stroke) => stroke.tier > 0)
    .map((stroke) => {
      const tier = STROKE_TIERS[stroke.tier]
      return `<path d="${stroke.d}" stroke="${strokes[stroke.cluster]}" stroke-width="${tier.width}" stroke-opacity="${tier.opacity}"/>`
    })
    .join('')
  return (
    `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${lines.width} ${lines.height}" preserveAspectRatio="xMidYMid slice">` +
    `<rect width="100%" height="100%" fill="${hsl(h, Math.min(0.5, s), 0.14)}"/>` +
    `<g opacity="0.78">${shapes}</g>` +
    `<g fill="none" stroke-linecap="round" stroke-linejoin="round" vector-effect="non-scaling-stroke">${outlines}</g>` +
    `</svg>`
  )
}

function acquire(key: string, lines: CoverLines, target: Rgb[]): string {
  const existing = images.get(key)
  if (existing) {
    existing.users += 1
    return existing.url
  }
  const url = URL.createObjectURL(new Blob([buildSvg(lines, target)], { type: 'image/svg+xml' }))
  images.set(key, { url, users: 1 })
  return url
}

function release(key: string): void {
  const entry = images.get(key)
  if (!entry) {
    return
  }
  entry.users -= 1
  if (entry.users <= 0) {
    window.setTimeout(() => {
      const current = images.get(key)
      if (current && current.users <= 0) {
        URL.revokeObjectURL(current.url)
        images.delete(key)
      }
    }, 30000)
  }
}

export function MiniCover({
  src,
  className = 'album-card__mini',
  native = false,
  always = false,
}: {
  src: string | null
  className?: string
  native?: boolean
  always?: boolean
}) {
  const context = useContext(CoverRemapContext)
  const stylizedEnabled = useStylizedCovers()
  const active = native ? stylizedEnabled || always : !!context
  const lines = useCoverLines(active ? src : null)
  const target = native ? lines?.centers ?? null : context
  const ready = active && !!lines && !!target && lines.centers.length === target.length
  const key = ready && src ? `${src}|${target.map((c) => c.map(Math.round).join(',')).join(';')}` : null
  const url = useMemo(() => (key && lines && target ? acquire(key, lines, target) : null), [key, lines, target])

  useEffect(() => {
    if (!key) {
      return
    }
    return () => {
      release(key)
    }
  }, [key])

  if (!url) {
    return null
  }
  return <img className={`cover ${className} is-loaded`} src={url} alt="" decoding="async" />
}
