import { useEffect, useState } from 'react'
import { BANDS } from './audioAnalyser'
import { hsl, toHsl } from './coverTheme'

const SIZE = 640
const BLUR_RADIUS = 3
const EDGE_PERCENTILE = 0.88
const MIN_STROKE = 40
const MIN_POINTS = 10
const SMOOTH_RADIUS = 2
const SIMPLIFY_EPSILON = 0.6
const TIER_LIMITS = [0.45, 0.75]
const CLUSTERS = 8
const CLUSTER_ITERATIONS = 10
const FIELD_SIZE = 112
const FIELD_BLUR = 2
const MIN_SHAPE_POINTS = 8
const MAX_SHAPES = 140
const GRAY_SATURATION = 0.1
const NEIGHBORS: [number, number][] = [[1, 0], [0, 1], [-1, 0], [0, -1], [1, 1], [-1, 1], [-1, -1], [1, -1]]
const cache = new Map<string, CoverLines | null>()
const pending = new Map<string, Promise<CoverLines | null>>()

export interface CoverLines {
  width: number
  height: number
  shapes: { d: string; fill: string; band: number; cluster: number }[]
  strokes: { d: string; stroke: string; tier: number; band: number; cluster: number }[]
  colors: string[]
  centers: Rgb[]
  weights: number[]
  dominant: number
}

interface EdgeMap {
  strength: Float32Array
  rgb: Uint8ClampedArray
  width: number
  height: number
}

interface Chain {
  points: Point[]
  weight: number
  color: Rgb
}

type Point = [number, number]
export type Rgb = [number, number, number]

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
  return { strength, rgb: pixels.data, width, height }
}

function walkChains(map: EdgeMap): Chain[] {
  const { strength, rgb, width, height } = map
  const visited = new Uint8Array(strength.length)
  const chains: Chain[] = []
  const isEdge = (x: number, y: number) => x >= 0 && y >= 0 && x < width && y < height && strength[y * width + x] > 0
  const degree = (x: number, y: number) => NEIGHBORS.filter(([dx, dy]) => isEdge(x + dx, y + dy)).length

  const walk = (start: number) => {
    const points: Point[] = []
    let weight = 0
    const color: Rgb = [0, 0, 0]
    let index = start
    while (index >= 0) {
      visited[index] = 1
      const x = index % width
      const y = (index - x) / width
      points.push([x, y])
      weight += strength[index]
      color[0] += rgb[index * 4]
      color[1] += rgb[index * 4 + 1]
      color[2] += rgb[index * 4 + 2]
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
      chains.push({ points, weight: weight / points.length, color: [color[0] / points.length, color[1] / points.length, color[2] / points.length] })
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

function toClosedPath(points: Point[], scale: number): string {
  const f = (n: number) => (n * scale).toFixed(1)
  const count = points.length
  let d = `M${f(points[0][0])} ${f(points[0][1])}`
  for (let i = 0; i < count; i++) {
    const p0 = points[(i - 1 + count) % count]
    const p1 = points[i]
    const p2 = points[(i + 1) % count]
    const p3 = points[(i + 2) % count]
    d += `C${f(p1[0] + (p2[0] - p0[0]) / 6)} ${f(p1[1] + (p2[1] - p0[1]) / 6)} ${f(p2[0] - (p3[0] - p1[0]) / 6)} ${f(p2[1] - (p3[1] - p1[1]) / 6)} ${f(p2[0])} ${f(p2[1])}`
  }
  return `${d}Z`
}

function sampleField(map: EdgeMap): { colors: Rgb[]; fieldWidth: number; fieldHeight: number; scale: number } {
  const scale = Math.max(map.width, map.height) / FIELD_SIZE
  const fieldWidth = Math.max(2, Math.round(map.width / scale))
  const fieldHeight = Math.max(2, Math.round(map.height / scale))
  const colors: Rgb[] = []
  for (let y = 0; y < fieldHeight; y++) {
    for (let x = 0; x < fieldWidth; x++) {
      const sx = Math.min(map.width - 1, Math.floor((x + 0.5) * scale))
      const sy = Math.min(map.height - 1, Math.floor((y + 0.5) * scale))
      const index = (sy * map.width + sx) * 4
      colors.push([map.rgb[index], map.rgb[index + 1], map.rgb[index + 2]])
    }
  }
  return { colors, fieldWidth, fieldHeight, scale: map.width / fieldWidth }
}

export function distance(a: Rgb, b: Rgb): number {
  return (a[0] - b[0]) ** 2 + (a[1] - b[1]) ** 2 + (a[2] - b[2]) ** 2
}

export function nearest(color: Rgb, centers: Rgb[]): number {
  let best = 0
  for (let i = 1; i < centers.length; i++) {
    if (distance(color, centers[i]) < distance(color, centers[best])) {
      best = i
    }
  }
  return best
}

export function cluster(colors: Rgb[]): { centers: Rgb[]; labels: Uint8Array } {
  let centers: Rgb[] = [colors[Math.floor(colors.length / 2)]]
  const closest = colors.map((color) => distance(color, centers[0]))
  while (centers.length < CLUSTERS) {
    let farthest = 0
    for (let i = 1; i < colors.length; i++) {
      if (closest[i] > closest[farthest]) {
        farthest = i
      }
    }
    const center = colors[farthest]
    centers.push(center)
    colors.forEach((color, i) => {
      closest[i] = Math.min(closest[i], distance(color, center))
    })
  }
  const labels = new Uint8Array(colors.length)
  for (let iteration = 0; iteration < CLUSTER_ITERATIONS; iteration++) {
    const sums = centers.map(() => [0, 0, 0, 0])
    colors.forEach((color, i) => {
      const label = nearest(color, centers)
      labels[i] = label
      sums[label][0] += color[0]
      sums[label][1] += color[1]
      sums[label][2] += color[2]
      sums[label][3] += 1
    })
    centers = centers.map((center, i) => (sums[i][3] > 0 ? [sums[i][0] / sums[i][3], sums[i][1] / sums[i][3], sums[i][2] / sums[i][3]] : center))
  }
  return { centers, labels }
}

function traceContours(field: Float32Array, width: number, height: number): Point[][] {
  const gw = width + 2
  const gh = height + 2
  const at = (x: number, y: number) => (x <= 0 || y <= 0 || x > width || y > height ? 0 : field[(y - 1) * width + (x - 1)])
  const hId = (x: number, y: number) => (y * (gw + 1) + x) * 2
  const vId = (x: number, y: number) => (y * (gw + 1) + x) * 2 + 1
  const positions = new Map<number, Point>()
  const links = new Map<number, number[]>()
  const crossing = (a: number, b: number) => (0.5 - a) / (b - a)
  const edgePoint = (id: number, x: number, y: number, horizontal: boolean): number => {
    if (!positions.has(id)) {
      positions.set(id, horizontal ? [x + crossing(at(x, y), at(x + 1, y)) - 1, y - 1] : [x - 1, y + crossing(at(x, y), at(x, y + 1)) - 1])
    }
    return id
  }
  const link = (a: number, b: number) => {
    links.set(a, [...(links.get(a) ?? []), b])
    links.set(b, [...(links.get(b) ?? []), a])
  }
  const table: Record<number, [string, string][]> = {
    1: [['L', 'B']], 2: [['B', 'R']], 3: [['L', 'R']], 4: [['T', 'R']], 5: [['L', 'T'], ['B', 'R']], 6: [['T', 'B']], 7: [['L', 'T']],
    8: [['L', 'T']], 9: [['T', 'B']], 10: [['T', 'R'], ['L', 'B']], 11: [['T', 'R']], 12: [['L', 'R']], 13: [['B', 'R']], 14: [['L', 'B']],
  }
  for (let y = 0; y < gh - 1; y++) {
    for (let x = 0; x < gw - 1; x++) {
      const code = (at(x, y) > 0.5 ? 8 : 0) | (at(x + 1, y) > 0.5 ? 4 : 0) | (at(x + 1, y + 1) > 0.5 ? 2 : 0) | (at(x, y + 1) > 0.5 ? 1 : 0)
      const segments = table[code]
      if (!segments) {
        continue
      }
      const resolve = (edge: string) => {
        if (edge === 'T') {
          return edgePoint(hId(x, y), x, y, true)
        }
        if (edge === 'B') {
          return edgePoint(hId(x, y + 1), x, y + 1, true)
        }
        if (edge === 'L') {
          return edgePoint(vId(x, y), x, y, false)
        }
        return edgePoint(vId(x + 1, y), x + 1, y, false)
      }
      for (const [a, b] of segments) {
        link(resolve(a), resolve(b))
      }
    }
  }
  const visited = new Set<number>()
  const loops: Point[][] = []
  for (const start of links.keys()) {
    if (visited.has(start)) {
      continue
    }
    const loop: Point[] = []
    let previous = -1
    let current = start
    while (current >= 0 && !visited.has(current)) {
      visited.add(current)
      loop.push(positions.get(current) as Point)
      const next = (links.get(current) ?? []).find((id) => id !== previous && !visited.has(id))
      previous = current
      current = next ?? -1
    }
    if (loop.length >= MIN_SHAPE_POINTS) {
      loops.push(loop)
    }
  }
  return loops
}

export function displayColor(color: Rgb, lightness: [number, number]): string | null {
  const { h, s, l } = toHsl(color[0], color[1], color[2])
  if (s < GRAY_SATURATION) {
    return null
  }
  return hsl(h, Math.min(0.95, Math.max(0.5, s * 1.4)), Math.min(lightness[1], Math.max(lightness[0], l)))
}

function polygonArea(loop: Point[]): number {
  let area = 0
  for (let i = 0; i < loop.length; i++) {
    const [x1, y1] = loop[i]
    const [x2, y2] = loop[(i + 1) % loop.length]
    area += x1 * y2 - x2 * y1
  }
  return Math.abs(area) / 2
}

function contains(loop: Point[], [px, py]: Point): boolean {
  let inside = false
  for (let i = 0, j = loop.length - 1; i < loop.length; j = i++) {
    const [xi, yi] = loop[i]
    const [xj, yj] = loop[j]
    if (yi > py !== yj > py && px < ((xj - xi) * (py - yi)) / (yj - yi) + xi) {
      inside = !inside
    }
  }
  return inside
}

function luminanceBands(centers: Rgb[]): number[] {
  const order = centers.map((center, i) => ({ i, luma: center[0] * 0.299 + center[1] * 0.587 + center[2] * 0.114 })).sort((a, b) => a.luma - b.luma)
  const bands = new Array(centers.length).fill(0)
  order.forEach(({ i }, rank) => {
    bands[i] = Math.min(BANDS - 1, Math.floor((rank * BANDS) / centers.length))
  })
  return bands
}

function buildShapes(centers: Rgb[], bands: number[], labels: Uint8Array, fieldWidth: number, fieldHeight: number, scale: number): CoverLines['shapes'] {
  const counts = centers.map((_, i) => labels.filter((label) => label === i).length)
  const dominant = counts.indexOf(Math.max(...counts))
  const candidates: { d: string; fill: string; band: number; cluster: number; area: number }[] = []
  centers.forEach((center, i) => {
    if (i === dominant || counts[i] === 0) {
      return
    }
    const fill = displayColor(center, [0.35, 0.6]) ?? 'currentColor'
    const mask = new Float32Array(labels.length)
    labels.forEach((label, index) => {
      mask[index] = label === i ? 1 : 0
    })
    const field = blur(mask, fieldWidth, fieldHeight, FIELD_BLUR)
    const loops = traceContours(field, fieldWidth, fieldHeight)
      .map((loop) => simplify(loop))
      .filter((loop) => loop.length >= 3)
      .map((loop) => ({ loop, area: polygonArea(loop) }))
      .sort((a, b) => b.area - a.area)
    const outers: { loop: Point[]; area: number; d: string }[] = []
    for (const item of loops) {
      const parent = outers.find((outer) => contains(outer.loop, item.loop[0]))
      const path = toClosedPath(item.loop, scale)
      if (parent) {
        parent.d += path
      } else {
        outers.push({ loop: item.loop, area: item.area, d: path })
      }
    }
    for (const outer of outers) {
      candidates.push({ d: outer.d, fill, band: bands[i], cluster: i, area: outer.area })
    }
  })
  return candidates
    .sort((a, b) => b.area - a.area)
    .slice(0, MAX_SHAPES)
    .map(({ d, fill, band, cluster: index }) => ({ d, fill, band, cluster: index }))
}

function vectorize(map: EdgeMap): CoverLines {
  const { colors, fieldWidth, fieldHeight, scale } = sampleField(map)
  const { centers, labels } = cluster(colors)
  const bands = luminanceBands(centers)
  const counts = centers.map((_, i) => labels.filter((label) => label === i).length)
  const groups = new Map<string, { d: string; stroke: string; tier: number; band: number; cluster: number }>()
  for (const chain of walkChains(map)) {
    const tier = chain.weight < TIER_LIMITS[0] ? 0 : chain.weight < TIER_LIMITS[1] ? 1 : 2
    const label = nearest(chain.color, centers)
    const stroke = displayColor(centers[label], [0.62, 0.8]) ?? 'currentColor'
    const key = `${label}|${tier}`
    const group = groups.get(key) ?? { d: '', stroke, tier, band: bands[label], cluster: label }
    group.d += toPath(simplify(smoothPoints(chain.points)))
    groups.set(key, group)
  }
  const palette = centers
    .map((center) => ({ color: displayColor(center, [0.55, 0.72]), luma: center[0] + center[1] + center[2] }))
    .filter((entry): entry is { color: string; luma: number } => entry.color !== null)
    .sort((a, b) => a.luma - b.luma)
    .map((entry) => entry.color)
  return {
    width: map.width,
    height: map.height,
    shapes: buildShapes(centers, bands, labels, fieldWidth, fieldHeight, scale),
    strokes: [...groups.values()].sort((a, b) => a.tier - b.tier),
    colors: palette,
    centers,
    weights: counts.map((count) => count / labels.length),
    dominant: counts.indexOf(Math.max(...counts)),
  }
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
    const job = pending.get(url) ?? render(url)
    pending.set(url, job)
    job.then((lines) => {
      cache.set(url, lines)
      pending.delete(url)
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
