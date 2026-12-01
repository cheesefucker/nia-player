import { useCoverLines } from '../coverLines'

export function Backdrop({ src, className }: { src: string | null | undefined; className: string }) {
  const lines = useCoverLines(src)
  return (
    <div className={`${className} cover-lines ${lines ? 'is-ready' : ''}`}>
      {lines && (
        <svg viewBox={`0 0 ${lines.width} ${lines.height}`} preserveAspectRatio="xMidYMid slice" aria-hidden="true">
          <g className="cover-lines__shapes">
            {lines.shapes.map((shape, i) => (
              <path key={i} d={shape.d} fill={shape.fill} fillRule="evenodd" />
            ))}
          </g>
          <g className="cover-lines__strokes">
            {lines.strokes.map((stroke, i) => (
              <path key={i} d={stroke.d} stroke={stroke.stroke} className={`cover-lines__tier-${stroke.tier}`} />
            ))}
          </g>
        </svg>
      )}
    </div>
  )
}
