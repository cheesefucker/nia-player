import { createContext, useContext, useEffect, useState } from 'react'
import { cluster, distance, nearest } from './coverLines'
import type { Rgb } from './coverLines'

const SIZE = 192
const DETAIL = 0.55
const SOFTNESS = 1400
const cache = new Map<string, string | null>()
const pending = new Map<string, Promise<string | null>>()

export const CoverRemapContext = createContext<Rgb[] | null>(null)

function features(centers: Rgb[]): { luma: number; chroma: number }[] {
  const raw = centers.map(([r, g, b]) => ({ luma: r * 0.299 + g * 0.587 + b * 0.114, chroma: Math.max(r, g, b) - Math.min(r, g, b) }))
  const rank = (values: number[]) => {
    const order = values.map((v, i) => ({ v, i })).sort((a, b) => a.v - b.v)
    const ranks = new Array(values.length).fill(0)
    order.forEach(({ i }, position) => {
      ranks[i] = values.length > 1 ? position / (values.length - 1) : 0
    })
    return ranks
  }
  const lumaRanks = rank(raw.map((f) => f.luma))
  const chromaRanks = rank(raw.map((f) => f.chroma))
  return raw.map((_, i) => ({ luma: lumaRanks[i], chroma: chromaRanks[i] }))
}

function matchClusters(source: Rgb[], weights: number[], target: Rgb[]): number[] {
  const from = features(source)
  const to = features(target)
  const cost = from.map((a) => to.map((b) => (a.luma - b.luma) ** 2 + 1.3 * (a.chroma - b.chroma) ** 2))
  let best: number[] = source.map((_, i) => i % target.length)
  let bestCost = Infinity
  const used = new Array(target.length).fill(false)
  const current: number[] = []
  const search = (index: number, total: number) => {
    if (total >= bestCost) {
      return
    }
    if (index === source.length) {
      bestCost = total
      best = [...current]
      return
    }
    for (let j = 0; j < target.length; j++) {
      if (used[j]) {
        continue
      }
      used[j] = true
      current.push(j)
      search(index + 1, total + cost[index][j] * weights[index])
      current.pop()
      used[j] = false
    }
  }
  search(0, 0)
  return best
}

function remap(image: HTMLImageElement, target: Rgb[]): Promise<string | null> {
  const canvas = document.createElement('canvas')
  canvas.width = SIZE
  canvas.height = SIZE
  const context = canvas.getContext('2d', { willReadFrequently: true })
  if (!context) {
    return Promise.resolve(null)
  }
  context.drawImage(image, 0, 0, SIZE, SIZE)
  const pixels = context.getImageData(0, 0, SIZE, SIZE)
  const colors: Rgb[] = []
  for (let i = 0; i < pixels.data.length; i += 4) {
    colors.push([pixels.data[i], pixels.data[i + 1], pixels.data[i + 2]])
  }
  const sample = colors.filter((_, i) => i % 9 === 0)
  const { centers } = cluster(sample)
  const weights = centers.map(() => 0)
  colors.forEach((color) => {
    weights[nearest(color, centers)] += 1
  })
  const total = colors.length
  const mapping = matchClusters(centers, weights.map((w) => 0.3 + w / total), target)
  colors.forEach((color, i) => {
    const out = [0, 0, 0]
    let sum = 0
    centers.forEach((source, k) => {
      const weight = Math.exp(-distance(color, source) / SOFTNESS)
      const destination = target[mapping[k]]
      for (let c = 0; c < 3; c++) {
        out[c] += (destination[c] + (color[c] - source[c]) * DETAIL) * weight
      }
      sum += weight
    })
    for (let c = 0; c < 3; c++) {
      pixels.data[i * 4 + c] = Math.round(out[c] / Math.max(sum, 1e-6))
    }
  })
  context.putImageData(pixels, 0, 0)
  return new Promise((resolve) => {
    canvas.toBlob((blob) => resolve(blob ? URL.createObjectURL(blob) : null), 'image/jpeg', 0.9)
  })
}

function load(url: string, target: Rgb[]): Promise<string | null> {
  return new Promise((resolve) => {
    const image = new Image()
    image.decoding = 'async'
    image.onload = () => {
      try {
        remap(image, target).then(resolve, () => resolve(null))
      } catch {
        resolve(null)
      }
    }
    image.onerror = () => resolve(null)
    image.src = url
  })
}

export function useRemappedCover(url: string | null): string | null {
  const target = useContext(CoverRemapContext)
  const key = url && target ? `${url}|${target.map((c) => c.map(Math.round).join(',')).join(';')}` : null
  const [, setReady] = useState<string | null>(null)

  useEffect(() => {
    if (!key || !url || !target || cache.has(key)) {
      return
    }
    let cancelled = false
    const job = pending.get(key) ?? load(url, target)
    pending.set(key, job)
    job.then((result) => {
      cache.set(key, result)
      pending.delete(key)
      if (!cancelled) {
        setReady(key)
      }
    })
    return () => {
      cancelled = true
    }
  }, [key, url, target])

  return key ? cache.get(key) ?? null : null
}
