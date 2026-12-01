import { useMemo, useRef } from 'react'
import { BANDS, createBandMeter, readSpectrum, useAnalyserFrame } from '../audioAnalyser'
import { useCoverLines } from '../coverLines'
import { usePlayer } from '../player/PlayerContext'

const SCALE = 0.035
const IDLE_FRAMES = 40

export function Backdrop({ src, className, coveredByNowPlaying = false }: { src: string | null | undefined; className: string; coveredByNowPlaying?: boolean }) {
  const lines = useCoverLines(src)
  const { playing } = usePlayer()
  const layersRef = useRef<(HTMLDivElement | null)[]>([])
  const meter = useMemo(() => createBandMeter(), [])
  const idleRef = useRef(0)

  const bands = useMemo(() => {
    if (!lines) {
      return []
    }
    return Array.from({ length: BANDS }, (_, band) => ({
      shapes: lines.shapes.filter((shape) => shape.band === band),
      strokes: lines.strokes.filter((stroke) => stroke.band === band),
    }))
  }, [lines])

  useAnalyserFrame(() => {
    const covered = coveredByNowPlaying && document.body.classList.contains('now-playing-open')
    if (covered || (!playing && idleRef.current > IDLE_FRAMES)) {
      return
    }
    const levels = meter(playing ? readSpectrum() : null)
    idleRef.current = levels.every((level) => level < 0.005) ? idleRef.current + 1 : 0
    layersRef.current.forEach((layer, band) => {
      if (layer) {
        const level = levels[band] ?? 0
        layer.style.transform = `scale(${(1 + level * SCALE).toFixed(4)})`
        layer.style.opacity = (0.72 + level * 0.28).toFixed(3)
      }
    })
  }, !!lines)

  return (
    <div className={`${className} cover-lines ${lines ? 'is-ready' : ''}`}>
      {lines &&
        bands.map((band, index) => (
          <div
            key={index}
            className="cover-lines__layer"
            ref={(element) => {
              layersRef.current[index] = element
            }}
          >
            <svg viewBox={`0 0 ${lines.width} ${lines.height}`} preserveAspectRatio="xMidYMid slice" aria-hidden="true">
              <g className="cover-lines__shapes">
                {band.shapes.map((shape, i) => (
                  <path key={i} d={shape.d} fill={shape.fill} fillRule="evenodd" />
                ))}
              </g>
              <g className="cover-lines__strokes">
                {band.strokes.map((stroke, i) => (
                  <path key={i} d={stroke.d} stroke={stroke.stroke} className={`cover-lines__tier-${stroke.tier}`} />
                ))}
              </g>
            </svg>
          </div>
        ))}
    </div>
  )
}
