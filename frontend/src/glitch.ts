import { useEffect, useRef, useState } from 'react'

/**
 * Text glitch for track changes, in two phases. Scramble: every step one random letter of the old
 * text turns into a random symbol, and one random symbol is inserted at a random place (or one
 * random character is cut) until the line is all symbols and has the new text's length. Reveal:
 * every step the symbols change to other random symbols and one random position settles on the
 * new text's letter.
 */
const SYMBOLS = 'ABCDEFGHJKLMNPQRSTUVWXYZ0123456789#$%&*+=?!<>/ЖФЯЮШДЛБ'
const SCRAMBLE_MS = 500
const REVEAL_MS = 700
const MIN_STEP_MS = 25
const MAX_STEP_MS = 60

function stepMs(total: number, steps: number): number {
  return Math.min(MAX_STEP_MS, Math.max(MIN_STEP_MS, total / Math.max(1, steps)))
}

function below(bound: number): number {
  return Math.floor(Math.random() * bound)
}

function randomSymbol(): string {
  return SYMBOLS[below(SYMBOLS.length)]
}

/** All frames of the glitch from `from` to `to`, and how many of them belong to the scramble phase. */
export function glitchFrames(from: string[], to: string[]): { frames: string[]; scramble: number } {
  const frames: string[] = []
  const cells = from.map((char) => ({ char, original: true }))
  for (;;) {
    const originals = cells.flatMap((cell, index) => (cell.original ? [index] : []))
    if (originals.length === 0 && cells.length === to.length) {
      break
    }
    if (originals.length > 0) {
      cells[originals[below(originals.length)]] = { char: randomSymbol(), original: false }
    }
    if (cells.length < to.length) {
      cells.splice(below(cells.length + 1), 0, { char: randomSymbol(), original: false })
    } else if (cells.length > to.length) {
      cells.splice(below(cells.length), 1)
    }
    frames.push(cells.map((cell) => cell.char).join(''))
  }
  const scramble = frames.length
  const pending = to.map((_, index) => index)
  const settled = to.map(() => false)
  while (pending.length > 0) {
    const index = pending.splice(below(pending.length), 1)[0]
    settled[index] = true
    frames.push(to.map((char, position) => (settled[position] ? char : randomSymbol())).join(''))
  }
  return { frames, scramble }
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
    const to = Array.from(target)
    const { frames, scramble } = glitchFrames(Array.from(shownRef.current), to)
    const scrambleMs = stepMs(SCRAMBLE_MS, scramble)
    const revealMs = stepMs(REVEAL_MS, to.length)
    let index = 0
    let timer = 0
    const show = (text: string) => {
      shownRef.current = text
      setShown(text)
    }
    const tick = () => {
      if (index >= frames.length) {
        show(target)
        return
      }
      show(frames[index])
      timer = window.setTimeout(tick, index < scramble ? scrambleMs : revealMs)
      index += 1
    }
    tick()
    return () => window.clearTimeout(timer)
  }, [target])

  return shown
}
