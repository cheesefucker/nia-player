const SIZE = 192
const BLOCK = 6
const FRAMES = 16

function buildFrames(): string[] {
  const canvas = document.createElement('canvas')
  canvas.width = SIZE
  canvas.height = SIZE
  const context = canvas.getContext('2d')
  if (!context) {
    return []
  }
  const blocks = SIZE / BLOCK
  const cells = Array.from({ length: blocks * blocks }, () => Math.random())
  const noise = Array.from({ length: SIZE * SIZE }, (_, i) => cells[Math.floor(Math.floor(i / SIZE) / BLOCK) * blocks + Math.floor((i % SIZE) / BLOCK)])
  const image = context.createImageData(SIZE, SIZE)
  const frames: string[] = []
  for (let frame = 0; frame <= FRAMES; frame++) {
    const threshold = frame / FRAMES
    noise.forEach((value, i) => {
      image.data[i * 4 + 3] = value >= threshold ? 255 : 0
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
