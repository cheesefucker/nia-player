import { useEffect, useState } from 'react'

const GRID = 3
const cache = new Map<string, string>()

const SPOTS = [
  '12% 10%',
  '50% 0%',
  '88% 10%',
  '0% 50%',
  '50% 50%',
  '100% 50%',
  '12% 90%',
  '50% 100%',
  '88% 90%',
]

function build(image: HTMLImageElement): string {
  const canvas = document.createElement('canvas')
  canvas.width = GRID
  canvas.height = GRID
  const context = canvas.getContext('2d', { willReadFrequently: true })
  if (!context) {
    return ''
  }
  context.drawImage(image, 0, 0, GRID, GRID)
  const pixels = context.getImageData(0, 0, GRID, GRID).data
  const layers: string[] = []
  for (let i = 0; i < GRID * GRID; i++) {
    const r = pixels[i * 4]
    const g = pixels[i * 4 + 1]
    const b = pixels[i * 4 + 2]
    layers.push(`radial-gradient(circle at ${SPOTS[i]}, rgb(${r} ${g} ${b}) 0%, rgb(${r} ${g} ${b} / 0) 55%)`)
  }
  const [r, g, b] = [0, 1, 2].map((channel) => {
    let sum = 0
    for (let i = 0; i < GRID * GRID; i++) {
      sum += pixels[i * 4 + channel]
    }
    return Math.round(sum / (GRID * GRID))
  })
  return `${layers.join(', ')}, rgb(${r} ${g} ${b})`
}

export function useCoverGlow(url: string | null | undefined): string | null {
  const [glow, setGlow] = useState<{ url: string; background: string } | null>(null)

  useEffect(() => {
    if (!url || cache.has(url)) {
      return
    }
    let cancelled = false
    const image = new Image()
    image.decoding = 'async'
    image.onload = () => {
      try {
        const background = build(image)
        cache.set(url, background)
        if (!cancelled) {
          setGlow({ url, background })
        }
      } catch {
        cache.set(url, '')
      }
    }
    image.src = url
    return () => {
      cancelled = true
    }
  }, [url])

  if (!url) {
    return null
  }
  return cache.get(url) || (glow?.url === url ? glow.background : null) || null
}
