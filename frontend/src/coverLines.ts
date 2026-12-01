import { useEffect, useState } from 'react'

const SIZE = 640
const BLUR_RADIUS = 3
const EDGE_PERCENTILE = 0.88
const MIN_STROKE = 40
const cache = new Map<string, string | null>()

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

function traceEdges(image: HTMLImageElement): HTMLCanvasElement | null {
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
  const soft = blur(strength, width, height, 1)
  const output = context.createImageData(width, height)
  for (let i = 0; i < soft.length; i++) {
    output.data[i * 4] = 255
    output.data[i * 4 + 1] = 255
    output.data[i * 4 + 2] = 255
    output.data[i * 4 + 3] = Math.round(Math.min(1, soft[i] * 2.2) * 255)
  }
  context.putImageData(output, 0, 0)
  return canvas
}

function render(url: string): Promise<string | null> {
  return new Promise((resolve) => {
    const image = new Image()
    image.decoding = 'async'
    image.onload = () => {
      let canvas: HTMLCanvasElement | null = null
      try {
        canvas = traceEdges(image)
      } catch {
        canvas = null
      }
      if (!canvas) {
        resolve(null)
        return
      }
      canvas.toBlob((blob) => resolve(blob ? URL.createObjectURL(blob) : null), 'image/png')
    }
    image.onerror = () => resolve(null)
    image.src = url
  })
}

export function useCoverLines(url: string | null | undefined): string | null {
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
