import { useLayoutEffect, useRef, useState } from 'react'

const BASE = 100
const GAP = 0.6
const MAX_VH = 0.1
const MAX_PX = 140
const SIDE_PADDING = 32

export function TitleBand({ artist, title }: { artist: string; title: string }) {
  const rootRef = useRef<HTMLDivElement>(null)
  const artistRef = useRef<HTMLSpanElement>(null)
  const titleRef = useRef<HTMLSpanElement>(null)
  const [size, setSize] = useState<number | null>(null)

  useLayoutEffect(() => {
    const measure = () => {
      const root = rootRef.current
      const left = artistRef.current
      const right = titleRef.current
      if (!root || !left || !right) {
        return
      }
      root.style.setProperty('--band-size', `${BASE}px`)
      const total = left.getBoundingClientRect().width + right.getBoundingClientRect().width + BASE * GAP
      const available = root.clientWidth - SIDE_PADDING * 2
      const fitted = (BASE * available) / Math.max(1, total)
      setSize(Math.min(fitted, Math.min(MAX_PX, window.innerHeight * MAX_VH)))
    }
    measure()
    window.addEventListener('resize', measure)
    document.fonts?.ready.then(measure)
    return () => {
      window.removeEventListener('resize', measure)
    }
  }, [artist, title])

  return (
    <div
      ref={rootRef}
      className={`now-playing__band ${size ? 'is-ready' : ''}`}
      style={size ? ({ '--band-size': `${size}px` } as React.CSSProperties) : undefined}
      aria-hidden="true"
    >
      <span ref={artistRef}>{artist}</span>
      <span ref={titleRef}>{title}</span>
    </div>
  )
}
