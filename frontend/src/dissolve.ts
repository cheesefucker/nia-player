const SIZE = 192
const FRAMES = 12
const SOFTNESS = 24
const EDGE = 0.5 / SOFTNESS + 0.01
const OCTAVES: [number, number][] = [
  [5, 0.6],
  [11, 0.28],
  [23, 0.12],
]

function smoothNoise(): Float32Array {
  const field = new Float32Array(SIZE * SIZE)
  const target = document.createElement('canvas')
  target.width = SIZE
  target.height = SIZE
  const context = target.getContext('2d', { willReadFrequently: true })
  if (!context) {
    return field
  }
  context.imageSmoothingEnabled = true
  context.imageSmoothingQuality = 'high'
  for (const [cells, weight] of OCTAVES) {
    const seed = document.createElement('canvas')
    seed.width = cells
    seed.height = cells
    const seedContext = seed.getContext('2d')
    if (!seedContext) {
      continue
    }
    const pixels = seedContext.createImageData(cells, cells)
    for (let i = 0; i < cells * cells; i++) {
      const value = Math.floor(Math.random() * 256)
      pixels.data[i * 4] = value
      pixels.data[i * 4 + 1] = value
      pixels.data[i * 4 + 2] = value
      pixels.data[i * 4 + 3] = 255
    }
    seedContext.putImageData(pixels, 0, 0)
    context.clearRect(0, 0, SIZE, SIZE)
    context.drawImage(seed, 0, 0, SIZE, SIZE)
    const scaled = context.getImageData(0, 0, SIZE, SIZE).data
    for (let i = 0; i < field.length; i++) {
      field[i] += (scaled[i * 4] / 255) * weight
    }
  }
  const sorted = Float32Array.from(field).sort()
  const low = sorted[Math.floor(sorted.length * 0.01)]
  const high = sorted[Math.floor(sorted.length * 0.99)]
  for (let i = 0; i < field.length; i++) {
    field[i] = Math.min(1, Math.max(0, (field[i] - low) / (high - low)))
  }
  return field
}

function buildFrames(): string[] {
  const canvas = document.createElement('canvas')
  canvas.width = SIZE
  canvas.height = SIZE
  const context = canvas.getContext('2d')
  if (!context) {
    return []
  }
  const noise = smoothNoise()
  const image = context.createImageData(SIZE, SIZE)
  const frames: string[] = []
  for (let frame = 0; frame <= FRAMES; frame++) {
    const threshold = -EDGE + (frame / FRAMES) * (1 + EDGE * 2)
    noise.forEach((value, i) => {
      image.data[i * 4 + 3] = Math.round(Math.min(1, Math.max(0, (value - threshold) * SOFTNESS + 0.5)) * 255)
    })
    context.putImageData(image, 0, 0)
    frames.push(canvas.toDataURL('image/png'))
  }
  return frames
}

export function installDissolve(): void {
  if (document.getElementById('dissolve-keyframes')) {
    return
  }
  const frames = buildFrames()
  if (frames.length === 0) {
    return
  }
  const steps = frames
    .map((frame, i) => {
      const at = ((i / (frames.length - 1)) * 100).toFixed(2)
      return `${at}% { -webkit-mask-image: url(${frame}); mask-image: url(${frame}); }`
    })
    .join('\n')
  const style = document.createElement('style')
  style.id = 'dissolve-keyframes'
  style.textContent = `@keyframes dissolve-out {\n${steps}\n}\n@keyframes dissolve-in {\n${steps}\n}`
  document.head.appendChild(style)
}
