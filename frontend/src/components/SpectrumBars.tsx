import { useEffect, useRef } from 'react'
import { averageRange, readSpectrum, useAnalyserFrame } from '../audioAnalyser'

const BAR_COUNT = 28
const MIN_HZ = 40
const MAX_HZ = 12000
const GRAVITY = 0.0035
const GAP = 0.18
const MONSTERCAT = 1.6

export function SpectrumBars({ colors, active }: { colors: string[]; active: boolean }) {
  const canvasRef = useRef<HTMLCanvasElement>(null)
  const levelsRef = useRef(new Float32Array(BAR_COUNT))
  const fallRef = useRef(new Float32Array(BAR_COUNT))
  const sizeRef = useRef({ width: 0, height: 0, ratio: 1 })

  useEffect(() => {
    const canvas = canvasRef.current
    if (!canvas) {
      return
    }
    const resize = () => {
      const ratio = Math.min(2, window.devicePixelRatio || 1)
      const width = canvas.clientWidth
      const height = canvas.clientHeight
      canvas.width = Math.round(width * ratio)
      canvas.height = Math.round(height * ratio)
      sizeRef.current = { width, height, ratio }
    }
    resize()
    const observer = new ResizeObserver(resize)
    observer.observe(canvas)
    return () => {
      observer.disconnect()
    }
  }, [])

  useAnalyserFrame(() => {
    const canvas = canvasRef.current
    const context = canvas?.getContext('2d')
    if (!canvas || !context) {
      return
    }
    const { width, height, ratio } = sizeRef.current
    const spectrum = active ? readSpectrum() : null
    context.setTransform(ratio, 0, 0, ratio, 0, 0)
    context.clearRect(0, 0, width, height)
    const gradient = context.createLinearGradient(0, height, 0, 0)
    const stops = colors.length > 0 ? colors : [getComputedStyle(canvas).color]
    stops.forEach((color, i) => {
      gradient.addColorStop(stops.length === 1 ? 0 : i / (stops.length - 1), color)
    })
    context.fillStyle = gradient
    const targets = new Float32Array(BAR_COUNT)
    for (let i = 0; i < BAR_COUNT; i++) {
      const from = MIN_HZ * (MAX_HZ / MIN_HZ) ** (i / BAR_COUNT)
      const to = MIN_HZ * (MAX_HZ / MIN_HZ) ** ((i + 1) / BAR_COUNT)
      const raw = spectrum ? averageRange(spectrum.data, spectrum.binHz, from, to) : 0
      targets[i] = Math.max(0, (raw - 0.15) / 0.85) ** 1.5
    }
    for (let i = 0; i < BAR_COUNT; i++) {
      for (let j = 0; j < BAR_COUNT; j++) {
        if (j !== i) {
          targets[j] = Math.max(targets[j], targets[i] / MONSTERCAT ** Math.abs(i - j))
        }
      }
    }
    const levels = levelsRef.current
    const fall = fallRef.current
    const step = width / BAR_COUNT
    const barWidth = step * (1 - GAP)
    for (let i = 0; i < BAR_COUNT; i++) {
      if (targets[i] >= levels[i]) {
        levels[i] = targets[i]
        fall[i] = 0
      } else {
        fall[i] += GRAVITY
        levels[i] = Math.max(targets[i], levels[i] - fall[i])
      }
      const barHeight = Math.max(3, levels[i] * height * 0.92)
      context.fillRect(Math.round(i * step + (step - barWidth) / 2), Math.round(height - barHeight), Math.round(barWidth), Math.ceil(barHeight))
    }
  }, true)

  return <canvas ref={canvasRef} className="spectrum-bars" aria-hidden="true" />
}
