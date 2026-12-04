import { useEffect, useRef, useState } from 'react'

/**
 * Text glitch for track changes: every step the letters not yet settled turn into random symbols,
 * and one more letter, from the left, settles on the new text.
 */
const SYMBOLS = 'ABCDEFGHJKLMNPQRSTUVWXYZ0123456789#$%&*+=?!<>/ЖФЯЮШДЛБ'
const TOTAL_MS = 800
const MIN_STEP_MS = 25
const MAX_STEP_MS = 60

export function glitchFrame(from: string[], to: string[], step: number): string {
  const total = Math.max(1, to.length)
  const length = Math.max(step, Math.round(from.length + ((to.length - from.length) * step) / total))
  let out = ''
  for (let index = 0; index < length; index++) {
    if (index < step) {
      out += to[index]
      continue
    }
    const near = index < to.length ? to[index] : from[index]
    out += near && /\s/.test(near) ? ' ' : SYMBOLS[Math.floor(Math.random() * SYMBOLS.length)]
  }
  return out
}

/** Shows `target`; when it changes, the previous text glitches into the new one. */
export function useGlitchText(target: string): string {
  const [shown, setShown] = useState(target)
  const shownRef = useRef(target)
  const firstRef = useRef(true)

  useEffect(() => {
    if (firstRef.current) {
      firstRef.current = false
      return
    }
    const from = Array.from(shownRef.current)
    const to = Array.from(target)
    const stepMs = Math.min(MAX_STEP_MS, Math.max(MIN_STEP_MS, TOTAL_MS / Math.max(1, to.length)))
    let step = 0
    const tick = () => {
      step += 1
      const text = step >= to.length ? target : glitchFrame(from, to, step)
      shownRef.current = text
      setShown(text)
      if (step >= to.length) {
        window.clearInterval(timer)
      }
    }
    const timer = window.setInterval(tick, stepMs)
    tick()
    return () => window.clearInterval(timer)
  }, [target])

  return shown
}
