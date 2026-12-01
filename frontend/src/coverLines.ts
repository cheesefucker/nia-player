import { useEffect, useState } from 'react'

const SIZE = 640
const BLUR_RADIUS = 3
const EDGE_PERCENTILE = 0.88
const MIN_STROKE = 40
const MIN_POINTS = 10
const SMOOTH_RADIUS = 2
const SIMPLIFY_EPSILON = 0.6
const TIER_LIMITS = [0.45, 0.75]
const NEIGHBORS: [number, number][] = [[1, 0], [0, 1], [-1, 0], [0, -1], [1, 1], [-1, 1], [-1, -1], [1, -1]]
const cache = new Map<string, CoverLines | null>()

export interface CoverLines {
  width: number
  height: number
  tiers: string[]
}

interface EdgeMap {
  strength: Float32Array
  width: number
  height: number
}

type Point = [number, number]

function blur(source: Float32Array, width: number, height: number, radius: number): Float32Array {
  const sigma = radius * 0.7
  const kernel: number[] = []
  let sum = 0
  for (let i = -radius; i <= radius; i++) {
    const weight = Math.exp(-(i * i) / (2 * sigma * sigma))
    kernel.push(weight)
    sum += weight
  }
  const normalized = kernel.map((weight) => weight / sum)
  const horizontal = new Float32Array(source.length)
  const result = new Float32Array(source.length)
  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) {
      let acc = 0
      for (let k = -radius; k <= radius; k++) {
        const sx = Math.min(width - 1, Math.max(0, x + k))
        acc += source[y * width + sx] * normalized[k + radius]
      }
      horizontal[y * width + x] = acc
    }
  }
  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) {
      let acc = 0
      for (let k = -radius; k <= radius; k++) {
        const sy = Math.min(height - 1, Math.max(0, y + k))
        acc += horizontal[sy * width + x] * normalized[k + radius]
      }
      result[y * width + x] = acc
    }
  }
  return result
}

function removeShortStrokes(strength: Float32Array, width: number, height: number): void {
  const visited = new Uint8Array(strength.length)
  const stack: number[] = []
  const component: number[] = []
  for (let start = 0; start < strength.length; start++) {
    if (visited[start] || strength[start] === 0) {
      continue
    }
    stack.push(start)
    visited[start] = 1
    component.length = 0
    while (stack.length > 0) {
      const index = stack.pop() as number
      component.push(index)
      const x = index % width
      const y = (index - x) / width
      for (let dy = -1; dy <= 1; dy++) {
        for (let dx = -1; dx <= 1; dx++) {
          const nx = x + dx
          const ny = y + dy
          if (nx < 0 || ny < 0 || nx >= width || ny >= height) {
            continue
          }
          const next = ny * width + nx
          if (!visited[next] && strength[next] > 0) {
            visited[next] = 1
            stack.push(next)
          }
        }
      }
    }
    if (component.length < MIN_STROKE) {
      for (const index of component) {
        strength[index] = 0
      }
    }
  }
}

function traceEdges(image: HTMLImageElement): EdgeMap | null {
  const ratio = image.naturalWidth / Math.max(1, image.naturalHeight)
  const width = ratio >= 1 ? SIZE : Math.round(SIZE * ratio)
  const height = ratio >= 1 ? Math.round(SIZE / ratio) : SIZE
  const canvas = document.createElement('canvas')
  canvas.width = width
  canvas.height = height
  const context = canvas.getContext('2d', { willReadFrequently: true })
  if (!context) {
    return null
  }
  context.drawImage(image, 0, 0, width, height)
  const pixels = context.getImageData(0, 0, width, height)
  const luma = new Float32Array(width * height)
  for (let i = 0; i < luma.length; i++) {
    luma[i] = (pixels.data[i * 4] * 0.299 + pixels.data[i * 4 + 1] * 0.587 + pixels.data[i * 4 + 2] * 0.114) / 255
  }
  const smooth = blur(luma, width, height, BLUR_RADIUS)
  const magnitude = new Float32Array(width * height)
  const direction = new Uint8Array(width * height)
  for (let y = 1; y < height - 1; y++) {
    for (let x = 1; x < width - 1; x++) {
      const at = (dx: number, dy: number) => smooth[(y + dy) * width + x + dx]
      const gx = at(1, -1) + 2 * at(1, 0) + at(1, 1) - at(-1, -1) - 2 * at(-1, 0) - at(-1, 1)
      const gy = at(-1, 1) + 2 * at(0, 1) + at(1, 1) - at(-1, -1) - 2 * at(0, -1) - at(1, -1)
      const index = y * width + x
      magnitude[index] = Math.hypot(gx, gy)
      const angle = ((Math.atan2(gy, gx) * 180) / Math.PI + 180) % 180
      direction[index] = angle < 22.5 || angle >= 157.5 ? 0 : angle < 67.5 ? 1 : angle < 112.5 ? 2 : 3
    }
  }
  const sorted = Float32Array.from(magnitude).sort()
  const threshold = Math.max(0.04, sorted[Math.floor(sorted.length * EDGE_PERCENTILE)])
  const strength = new Float32Array(width * height)
  const offsets: [number, number][] = [[1, 0], [1, 1], [0, 1], [-1, 1]]
  for (let y = 1; y < height - 1; y++) {
    for (let x = 1; x < width - 1; x++) {
      const index = y * width + x
      const m = magnitude[index]
      if (m < threshold * 0.5) {
        continue
      }
      const [dx, dy] = offsets[direction[index]]
      if (m < magnitude[index + dy * width + dx] || m < magnitude[index - dy * width - dx]) {
        continue
      }
      strength[index] = Math.min(1, (m - threshold * 0.5) / threshold)
    }
  }
  removeShortStrokes(strength, width, height)
  return { strength, width, height }
}

function walkChains(map: EdgeMap): { points: Point[]; weight: number }[] {
  const { strength, width, height } = map
  const visited = new Uint8Array(strength.length)
  const chains: { points: Point[]; weight: number }[] = []
  const isEdge = (x: number, y: number) => x >= 0 && y >= 0 && x < width && y < height && strength[y * width + x] > 0
  const degree = (x: number, y: number) => NEIGHBORS.filter(([dx, dy]) => isEdge(x + dx, y + dy)).length

  const walk = (start: number) => {
    const points: Point[] = []
    let weight = 0
    let index = start
    while (index >= 0) {
      visited[index] = 1
      const x = index % width
      const y = (index - x) / width
      points.push([x, y])
      weight += strength[index]
      let next = -1
      for (const [dx, dy] of NEIGHBORS) {
        const nx = x + dx
        const ny = y + dy
        if (isEdge(nx, ny) && !visited[ny * width + nx]) {
          next = ny * width + nx
          break
        }
      }
      index = next
    }
    if (points.length >= MIN_POINTS) {
      chains.push({ points, weight: weight / points.length })
    }
  }

  for (let index = 0; index < strength.length; index++) {
    const x = index % width
    const y = (index - x) / width
    if (strength[index] > 0 && !visited[index] && degree(x, y) === 1) {
      walk(index)
    }
  }
  for (let index = 0; index < strength.length; index++) {
    if (strength[index] > 0 && !visited[index]) {
      walk(index)
    }
  }
  return chains
}

function smoothPoints(points: Point[]): Point[] {
  return points.map((point, i) => {
    if (i === 0 || i === points.length - 1) {
      return point
    }
    let sx = 0
    let sy = 0
    let count = 0
    for (let k = Math.max(0, i - SMOOTH_RADIUS); k <= Math.min(points.length - 1, i + SMOOTH_RADIUS); k++) {
      sx += points[k][0]
      sy += points[k][1]
      count += 1
    }
    return [sx / count, sy / count]
  })
}

function simplify(points: Point[]): Point[] {
  if (points.length < 3) {
    return points
  }
  const keep = new Uint8Array(points.length)
  keep[0] = 1
  keep[points.length - 1] = 1
  const stack: [number, number][] = [[0, points.length - 1]]
  while (stack.length > 0) {
    const [first, last] = stack.pop() as [number, number]
    const [ax, ay] = points[first]
    const [bx, by] = points[last]
    const length = Math.hypot(bx - ax, by - ay) || 1
    let farthest = -1
    let distance = SIMPLIFY_EPSILON
    for (let i = first + 1; i < last; i++) {
      const d = Math.abs((by - ay) * points[i][0] - (bx - ax) * points[i][1] + bx * ay - by * ax) / length
      if (d > distance) {
        distance = d
        farthest = i
      }
    }
    if (farthest >= 0) {
      keep[farthest] = 1
      stack.push([first, farthest], [farthest, last])
    }
  }
  return points.filter((_, i) => keep[i])
}

function toPath(points: Point[]): string {
  const f = (n: number) => n.toFixed(1)
  let d = `M${f(points[0][0])} ${f(points[0][1])}`
  for (let i = 0; i < points.length - 1; i++) {
    const p0 = points[i - 1] ?? points[i]
    const p1 = points[i]
    const p2 = points[i + 1]
    const p3 = points[i + 2] ?? p2
    const c1x = p1[0] + (p2[0] - p0[0]) / 6
    const c1y = p1[1] + (p2[1] - p0[1]) / 6
    const c2x = p2[0] - (p3[0] - p1[0]) / 6
    const c2y = p2[1] - (p3[1] - p1[1]) / 6
    d += `C${f(c1x)} ${f(c1y)} ${f(c2x)} ${f(c2y)} ${f(p2[0])} ${f(p2[1])}`
  }
  return d
}

function vectorize(map: EdgeMap): CoverLines {
  const tiers = ['', '', '']
  for (const chain of walkChains(map)) {
    const tier = chain.weight < TIER_LIMITS[0] ? 0 : chain.weight < TIER_LIMITS[1] ? 1 : 2
    tiers[tier] += toPath(simplify(smoothPoints(chain.points)))
  }
  return { width: map.width, height: map.height, tiers }
}

function render(url: string): Promise<CoverLines | null> {
  return new Promise((resolve) => {
    const image = new Image()
    image.decoding = 'async'
    image.onload = () => {
      try {
        const map = traceEdges(image)
        resolve(map ? vectorize(map) : null)
      } catch {
        resolve(null)
      }
    }
    image.onerror = () => resolve(null)
    image.src = url
  })
}

export function useCoverLines(url: string | null | undefined): CoverLines | null {
  const [, setReady] = useState<string | null>(null)

  useEffect(() => {
    if (!url || cache.has(url)) {
      return
    }
    let cancelled = false
    render(url).then((lines) => {
      cache.set(url, lines)
      if (!cancelled) {
        setReady(url)
      }
    })
    return () => {
      cancelled = true
    }
  }, [url])

  return url ? cache.get(url) ?? null : null
}
