import { useEffect, useRef, useState } from 'react'

/**
 * Text glitch for track changes, in two phases: first the whole line turns into random symbols
 * while its length moves to the new text's length, then the symbols settle on the new text one
 * letter per step, from the left.
 */
const SYMBOLS = 'ABCDEFGHJKLMNPQRSTUVWXYZ0123456789#$%&*+=?!<>/ЖФЯЮШДЛБ'
const SCRAMBLE_STEPS = 6
const SCRAMBLE_MS = 50
const REVEAL_MS = 700
const MIN_STEP_MS = 25
const MAX_STEP_MS = 60

function randomSymbol(): string {
  return SYMBOLS[Math.floor(Math.random() * SYMBOLS.length)]
}

/** The text at `step`: steps up to SCRAMBLE_STEPS scramble and resize, the later ones settle letters. */
export function glitchFrame(from: number, to: string[], step: number): string {
  const scrambling = step <= SCRAMBLE_STEPS
  const length = scrambling ? Math.round(from + ((to.length - from) * step) / SCRAMBLE_STEPS) : to.length
  const settled = scrambling ? 0 : Math.min(to.length, step - SCRAMBLE_STEPS)
  let out = ''
  for (let index = 0; index < length; index++) {
    out += index < settled ? to[index] : randomSymbol()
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
    const from = Array.from(shownRef.current).length
    const to = Array.from(target)
    const total = SCRAMBLE_STEPS + to.length
    const revealMs = Math.min(MAX_STEP_MS, Math.max(MIN_STEP_MS, REVEAL_MS / Math.max(1, to.length)))
    let step = 0
    let timer = 0
    const show = (text: string) => {
      shownRef.current = text
      setShown(text)
    }
    const tick = () => {
      step += 1
      if (step >= total) {
        show(target)
        return
      }
      show(glitchFrame(from, to, step))
      timer = window.setTimeout(tick, step < SCRAMBLE_STEPS ? SCRAMBLE_MS : revealMs)
    }
    tick()
    return () => window.clearTimeout(timer)
  }, [target])

  return shown
}
