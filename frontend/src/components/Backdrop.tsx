import { useCoverLines } from '../coverLines'

export function Backdrop({ src, className }: { src: string | null | undefined; className: string }) {
  const lines = useCoverLines(src)
  return (
    <div className={`${className} cover-lines ${lines ? 'is-ready' : ''}`}>
      {lines && (
        <svg viewBox={`0 0 ${lines.width} ${lines.height}`} preserveAspectRatio="xMidYMid slice" aria-hidden="true">
          {lines.tiers.map((d, tier) => (d ? <path key={tier} d={d} className={`cover-lines__tier-${tier}`} /> : null))}
        </svg>
      )}
    </div>
  )
}
