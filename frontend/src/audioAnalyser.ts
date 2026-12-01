import { useEffect, useRef } from 'react'
import { BANDS } from './bands'

export { BANDS }

const FFT_SIZE = 2048
const BAND_EDGES = [30, 160, 700, 3000, 12000]
const MEAN_RATE = 0.03
const ATTACK = 0.6
const RELEASE = 0.12

interface Analyser {
  context: AudioContext
  node: AnalyserNode
  data: Uint8Array<ArrayBuffer>
}

let analyser: Analyser | null = null
const connected = new WeakSet<HTMLMediaElement>()

export function connectAnalyser(audio: HTMLMediaElement): void {
  if (analyser) {
    if (analyser.context.state === 'suspended') {
      analyser.context.resume().catch(() => undefined)
    }
    return
  }
  if (connected.has(audio) || (navigator.userActivation && !navigator.userActivation.hasBeenActive)) {
    return
  }
  try {
    const context = new AudioContext()
    const source = context.createMediaElementSource(audio)
    const node = context.createAnalyser()
    node.fftSize = FFT_SIZE
    node.smoothingTimeConstant = 0.72
    source.connect(node)
    node.connect(context.destination)
    connected.add(audio)
    analyser = { context, node, data: new Uint8Array(node.frequencyBinCount) }
    context.resume().catch(() => undefined)
  } catch {
    analyser = null
  }
}

export function readSpectrum(): { data: Uint8Array; binHz: number } | null {
  if (!analyser || analyser.context.state !== 'running') {
    return null
  }
  analyser.node.getByteFrequencyData(analyser.data)
  return { data: analyser.data, binHz: analyser.context.sampleRate / FFT_SIZE }
}

export function averageRange(data: Uint8Array, binHz: number, from: number, to: number): number {
  const start = Math.max(1, Math.floor(from / binHz))
  const end = Math.min(data.length - 1, Math.max(start, Math.ceil(to / binHz)))
  let sum = 0
  for (let i = start; i <= end; i++) {
    sum += data[i]
  }
  return sum / (end - start + 1) / 255
}

export function createBandMeter(): (spectrum: { data: Uint8Array; binHz: number } | null) => number[] {
  const means = new Array(BANDS).fill(0)
  const levels = new Array(BANDS).fill(0)
  return (spectrum) => {
    for (let band = 0; band < BANDS; band++) {
      const raw = spectrum ? averageRange(spectrum.data, spectrum.binHz, BAND_EDGES[band], BAND_EDGES[band + 1]) : 0
      means[band] += (raw - means[band]) * MEAN_RATE
      const target = Math.min(1, Math.max(0, (raw - means[band] * 0.8) * 3.2))
      levels[band] += (target - levels[band]) * (target > levels[band] ? ATTACK : RELEASE)
    }
    return levels
  }
}

export function useAnalyserFrame(callback: () => void, active: boolean): void {
  const callbackRef = useRef(callback)

  useEffect(() => {
    callbackRef.current = callback
  })

  useEffect(() => {
    if (!active) {
      return
    }
    let frame = 0
    const tick = () => {
      callbackRef.current()
      frame = requestAnimationFrame(tick)
    }
    frame = requestAnimationFrame(tick)
    return () => {
      cancelAnimationFrame(frame)
    }
  }, [active])
}
