import { useMemo, useRef } from 'react'
import type { CSSProperties } from 'react'
import { BANDS, createBandMeter, readSpectrum, useAnalyserFrame } from '../audioAnalyser'
import { useCoverLines } from '../coverLines'
import { usePlayer } from '../player/PlayerContext'

export function Backdrop({ src, className }: { src: string | null | undefined; className: string }) {
  const lines = useCoverLines(src)
  const { playing } = usePlayer()
  const rootRef = useRef<HTMLDivElement>(null)
  const meter = useMemo(() => createBandMeter(), [])
  const idleRef = useRef(0)

  useAnalyserFrame(() => {
    const root = rootRef.current
    if (!root || (!playing && idleRef.current > 30)) {
      return
    }
    const levels = meter(playing ? readSpectrum() : null)
    const total = levels.reduce((sum, level) => sum + level, 0)
    idleRef.current = total < 0.01 ? idleRef.current + 1 : 0
    for (let band = 0; band < BANDS; band++) {
      root.style.setProperty(`--band${band}`, levels[band].toFixed(3))
    }
  }, !!lines)

  return (
    <div ref={rootRef} className={`${className} cover-lines ${lines ? 'is-ready' : ''}`}>
      {lines && (
        <svg viewBox={`0 0 ${lines.width} ${lines.height}`} preserveAspectRatio="xMidYMid slice" aria-hidden="true">
          <g className="cover-lines__shapes">
            {lines.shapes.map((shape, i) => (
              <path key={i} d={shape.d} fill={shape.fill} fillRule="evenodd" style={{ '--level': `var(--band${shape.band})` } as CSSProperties} />
            ))}
          </g>
          <g className="cover-lines__strokes">
            {lines.strokes.map((stroke, i) => (
              <path
                key={i}
                d={stroke.d}
                stroke={stroke.stroke}
                className={`cover-lines__tier-${stroke.tier}`}
                style={{ '--level': `var(--band${stroke.band})` } as CSSProperties}
              />
            ))}
          </g>
        </svg>
      )}
    </div>
  )
}
