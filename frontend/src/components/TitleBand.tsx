import { useLayoutEffect, useMemo, useRef, useState } from 'react'
import type { CSSProperties } from 'react'
import { BANDS, createBandMeter, readSpectrum, useAnalyserFrame } from '../audioAnalyser'
import { useCoverLines } from '../coverLines'
import { useGlitchText } from '../glitch'

const BASE = 100
const GHOST_MIN_OFFSET = 6
const GHOST_OFFSET_STEP = 4
const SIDE_PADDING = 32
const DOCK_WIDTH = 560
const MOBILE = 760
const IDLE_FRAMES = 30

function bandTint(colors: string[], band: number): string | undefined {
  if (colors.length === 0) {
    return undefined
  }
  const index = Math.min(colors.length - 1, Math.floor(((band + 0.5) * colors.length) / BANDS))
  return colors[index]
}

export function TitleBand({ artist, title, active, cover }: { artist: string; title: string; active: boolean; cover: string | null }) {
  const rootRef = useRef<HTMLDivElement>(null)
  const artistRef = useRef<HTMLSpanElement>(null)
  const titleRef = useRef<HTMLSpanElement>(null)
  const shownArtist = useGlitchText(artist)
  const shownTitle = useGlitchText(title)
  const ghostArtistRef = useRef<(HTMLSpanElement | null)[]>([])
  const ghostTitleRef = useRef<(HTMLSpanElement | null)[]>([])
  const meter = useMemo(() => createBandMeter(), [])
  const idleRef = useRef(0)
  const lines = useCoverLines(cover)
  const [artistSize, setArtistSize] = useState<number | null>(null)
  const [titleSize, setTitleSize] = useState<number | null>(null)

  useLayoutEffect(() => {
    const measure = () => {
      const root = rootRef.current
      const left = artistRef.current
      const right = titleRef.current
      if (!root || !left || !right) {
        return
      }
      const leftWidth = left.getBoundingClientRect().width
      const rightWidth = right.getBoundingClientRect().width
      const available = root.clientWidth - SIDE_PADDING * 2
      const docked = window.innerWidth > MOBILE
      const limit = (value: string | null) => {
        const parsed = value ? parseFloat(value) : 0
        return Number.isFinite(parsed) && parsed > 0 ? parsed : 100
      }
      const limitPx = limit(getComputedStyle(root).getPropertyValue('--band-limit'))
      const artistAvailable = docked
        ? available - DOCK_WIDTH / 2
        : available
      const titleAvailable = docked
        ? available - DOCK_WIDTH
        : available
      setArtistSize(Math.min(limitPx, (2 * BASE * artistAvailable) / Math.max(1, leftWidth)))
      setTitleSize(Math.min(limitPx, (2 * BASE * titleAvailable) / Math.max(1, rightWidth)))
    }
    measure()
    window.addEventListener('resize', measure)
    document.fonts?.ready.then(measure)
    return () => {
      window.removeEventListener('resize', measure)
    }
  }, [artist, title])

  useAnalyserFrame(() => {
    if (!active && idleRef.current > IDLE_FRAMES) {
      return
    }
    const levels = meter(active ? readSpectrum() : null)
    idleRef.current = levels.every((level) => level < 0.01) ? idleRef.current + 1 : 0
    for (let band = 0; band < BANDS; band++) {
      const offset = (levels[band] * (GHOST_MIN_OFFSET + band * GHOST_OFFSET_STEP)).toFixed(2)
      const ghostArtist = ghostArtistRef.current[band]
      const ghostTitle = ghostTitleRef.current[band]
      if (ghostArtist) {
        ghostArtist.style.transform = `translate(-${offset}px, -${offset}px)`
      }
      if (ghostTitle) {
        ghostTitle.style.transform = `translate(${offset}px, ${offset}px)`
      }
    }
  }, true)

  return (
    <div
      ref={rootRef}
      className={`now-playing__band ${artistSize && titleSize ? 'is-ready' : ''}`}
      aria-hidden="true"
    >
      {Array.from({ length: BANDS }, (_, band) => (
        <div
          key={band}
          className={`now-playing__ghost now-playing__ghost--${band}`}
          style={lines ? ({ '--band-tint': bandTint(lines.colors, band) } as CSSProperties) : undefined}
        >
          <span
            ref={(element) => {
              ghostArtistRef.current[band] = element
            }}
            className="now-playing__ghost--artist"
            style={artistSize ? ({ '--ghost-size': `${artistSize}px` } as CSSProperties) : undefined}
          >
            {shownArtist}
          </span>
          <span
            ref={(element) => {
              ghostTitleRef.current[band] = element
            }}
            className="now-playing__ghost--title"
            style={titleSize ? ({ '--ghost-size': `${titleSize}px` } as CSSProperties) : undefined}
          >
            {shownTitle}
          </span>
        </div>
      ))}
      <span ref={artistRef} className="now-playing__band-measure" style={artistSize ? ({ '--band-size': `${artistSize}px` } as CSSProperties) : undefined}>
        {artist}
      </span>
      <span ref={titleRef} className="now-playing__band-measure" style={titleSize ? ({ '--band-size': `${titleSize}px` } as CSSProperties) : undefined}>
        {title}
      </span>
      <span style={artistSize ? ({ '--band-size': `${artistSize}px` } as CSSProperties) : undefined}>{shownArtist}</span>
      <span
        className="now-playing__band--title"
        style={titleSize ? ({ '--band-size': `${titleSize}px` } as CSSProperties) : undefined}
      >
        {shownTitle}
      </span>
    </div>
  )
}
