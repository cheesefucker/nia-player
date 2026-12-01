import { createContext } from 'react'
import type { Rgb } from './coverLines'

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

export function matchClusters(source: Rgb[], weights: number[], target: Rgb[]): number[] {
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
      search(index + 1, total + cost[index][j] * (0.3 + weights[index]))
      current.pop()
      used[j] = false
    }
  }
  search(0, 0)
  return best
}
