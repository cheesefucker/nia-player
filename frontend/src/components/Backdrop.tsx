import { useMemo, useRef } from 'react'
import type { CSSProperties } from 'react'
import { BANDS, createBandMeter, readSpectrum, useAnalyserFrame } from '../audioAnalyser'
import { useCoverLines } from '../coverLines'
import { usePlayer } from '../player/PlayerContext'

const SCALE = 0.035
const IDLE_FRAMES = 40

export function Backdrop({ src, className, coveredByNowPlaying = false, opaque = false }: { src: string | null | undefined; className: string; coveredByNowPlaying?: boolean; opaque?: boolean }) {
  const lines = useCoverLines(src)
  const { playing } = usePlayer()
  const shapeLayersRef = useRef<(HTMLDivElement | null)[]>([])
  const strokeLayersRef = useRef<(HTMLDivElement | null)[]>([])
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
    bands.forEach((_, band) => {
      const level = levels[band] ?? 0
      const transform = `scale(${(1 + level * SCALE).toFixed(4)})`
      const opacity = opaque ? '1' : (0.72 + level * 0.28).toFixed(3)
      const shapeLayer = shapeLayersRef.current[band]
      if (shapeLayer) {
        shapeLayer.style.transform = transform
        shapeLayer.style.opacity = opacity
      }
      const strokeLayer = strokeLayersRef.current[band]
      if (strokeLayer) {
        strokeLayer.style.transform = transform
        strokeLayer.style.opacity = opacity
      }
    })
  }, !!lines)

  const layerStyle = (fillColor: string | undefined, strokeColor: string | undefined): CSSProperties | undefined => {
    if (!opaque) {
      return undefined
    }
    const style: Record<string, string> = {}
    if (fillColor) {
      style['--shape-color'] = fillColor
    }
    if (strokeColor) {
      style['--stroke-color'] = strokeColor
    }
    return style as CSSProperties
  }

  return (
    <div className={`${className} cover-lines ${lines ? 'is-ready' : ''}`}>
      {lines &&
        bands.map((band, index) => (
          <div
            key={`shapes-${index}`}
            className="cover-lines__layer"
            ref={(element) => {
              shapeLayersRef.current[index] = element
            }}
          >
            <svg viewBox={`0 0 ${lines.width} ${lines.height}`} preserveAspectRatio="xMidYMid slice" aria-hidden="true">
              <g className="cover-lines__shapes">
                {band.shapes.map((shape, i) => (
                  <path
                    key={i}
                    d={shape.d}
                    fill={shape.fill}
                    fillRule="evenodd"
                    style={layerStyle(shape.fill, undefined)}
                  />
                ))}
              </g>
            </svg>
          </div>
        ))}
      {lines &&
        bands.map((band, index) => (
          <div
            key={`strokes-${index}`}
            className="cover-lines__layer"
            ref={(element) => {
              strokeLayersRef.current[index] = element
            }}
          >
            <svg viewBox={`0 0 ${lines.width} ${lines.height}`} preserveAspectRatio="xMidYMid slice" aria-hidden="true">
              <g className="cover-lines__strokes">
                {band.strokes.map((stroke, i) => (
                  <path
                    key={i}
                    d={stroke.d}
                    stroke={stroke.stroke}
                    className={`cover-lines__tier-${stroke.tier}`}
                    style={layerStyle(undefined, stroke.stroke)}
                  />
                ))}
              </g>
            </svg>
          </div>
        ))}
    </div>
  )
}
