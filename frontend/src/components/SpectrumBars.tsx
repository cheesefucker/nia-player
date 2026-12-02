import { useEffect, useRef } from 'react'
import type { CSSProperties } from 'react'
import { averageRange, readSpectrum, useAnalyserFrame } from '../audioAnalyser'

const MIN_HZ = 40
const MAX_HZ = 12000
const GRAVITY = 0.0035
const MONSTERCAT = 1.6
const MIN_LEVEL = 0.004
const IDLE_FRAMES = 90

export function SpectrumBars({ colors, active, count = 28, maxHeight = 0.92 }: { colors: string[]; active: boolean; count?: number; maxHeight?: number }) {
  const barsRef = useRef<(HTMLDivElement | null)[]>([])
  const levelsRef = useRef(new Float32Array(count))
  const fallRef = useRef(new Float32Array(count))
  const targetsRef = useRef(new Float32Array(count))
  const idleRef = useRef(0)

  useEffect(() => {
    levelsRef.current = new Float32Array(count)
    fallRef.current = new Float32Array(count)
    targetsRef.current = new Float32Array(count)
  }, [count])

  useAnalyserFrame(() => {
    if (!active && idleRef.current > IDLE_FRAMES) {
      return
    }
    const spectrum = active ? readSpectrum() : null
    const targets = targetsRef.current
    for (let i = 0; i < count; i++) {
      const from = MIN_HZ * (MAX_HZ / MIN_HZ) ** (i / count)
      const to = MIN_HZ * (MAX_HZ / MIN_HZ) ** ((i + 1) / count)
      const raw = spectrum ? averageRange(spectrum.data, spectrum.binHz, from, to) : 0
      targets[i] = Math.max(0, (raw - 0.15) / 0.85) ** 1.5
    }
    for (let i = 0; i < count; i++) {
      for (let j = 0; j < count; j++) {
        if (j !== i) {
          targets[j] = Math.max(targets[j], targets[i] / MONSTERCAT ** Math.abs(i - j))
        }
      }
    }
    const levels = levelsRef.current
    const fall = fallRef.current
    let total = 0
    for (let i = 0; i < count; i++) {
      if (targets[i] >= levels[i]) {
        levels[i] = targets[i]
        fall[i] = 0
      } else {
        fall[i] += GRAVITY
        levels[i] = Math.max(targets[i], levels[i] - fall[i])
      }
      total += levels[i]
      const bar = barsRef.current[i]
      if (bar) {
        bar.style.transform = `scaleY(${Math.max(MIN_LEVEL, levels[i] * maxHeight).toFixed(4)})`
      }
    }
    idleRef.current = total < 0.01 ? idleRef.current + 1 : 0
  }, true)

  const mix = (color: string) => `color-mix(in srgb, ${color} 22%, var(--pal-base))`
  const stops = colors.length > 1 ? `${mix(colors[0])}, ${mix(colors[colors.length - 1])}` : `${mix('currentColor')}, ${mix('currentColor')}`
  const style = { '--bars-mixed': `linear-gradient(to top, ${stops})` } as CSSProperties

  return (
    <div className="spectrum-bars" style={style} aria-hidden="true">
      {Array.from({ length: count }, (_, i) => (
        <div
          key={i}
          className="spectrum-bars__bar"
          ref={(element) => {
            barsRef.current[i] = element
          }}
        />
      ))}
    </div>
  )
}
