import { useContext, useMemo } from 'react'
import { displayColor, useCoverLines } from '../coverLines'
import { CoverRemapContext, matchClusters } from '../coverRemap'
import { hsl, toHsl } from '../coverTheme'

export function MiniCover({ src, className = 'album-card__mini', native = false }: { src: string | null; className?: string; native?: boolean }) {
  const context = useContext(CoverRemapContext)
  const lines = useCoverLines(native || context ? src : null)
  const target = native ? lines?.centers ?? null : context

  const art = useMemo(() => {
    if (!lines || !target || lines.centers.length !== target.length) {
      return null
    }
    const mapping = matchClusters(lines.centers, lines.weights, target)
    const background = target[mapping[lines.dominant]]
    const { h, s } = toHsl(background[0], background[1], background[2])
    return {
      background: hsl(h, Math.min(0.5, s), 0.14),
      fills: lines.centers.map((_, i) => displayColor(target[mapping[i]], [0.3, 0.55]) ?? 'currentColor'),
      strokes: lines.centers.map((_, i) => displayColor(target[mapping[i]], [0.62, 0.82]) ?? 'currentColor'),
    }
  }, [lines, target])

  if (!lines || !art) {
    return null
  }
  return (
    <div className={`cover ${className}`} style={{ background: art.background }}>
      <svg viewBox={`0 0 ${lines.width} ${lines.height}`} preserveAspectRatio="xMidYMid slice" aria-hidden="true">
        <g className="album-card__mini-shapes">
          {lines.shapes.map((shape, i) => (
            <path key={i} d={shape.d} fill={art.fills[shape.cluster]} fillRule="evenodd" />
          ))}
        </g>
        <g className="album-card__mini-strokes">
          {lines.strokes
            .filter((stroke) => stroke.tier > 0)
            .map((stroke, i) => (
              <path key={i} d={stroke.d} stroke={art.strokes[stroke.cluster]} className={`album-card__mini-tier-${stroke.tier}`} />
            ))}
        </g>
      </svg>
    </div>
  )
}
