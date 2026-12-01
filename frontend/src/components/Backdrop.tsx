import { useCoverGlow } from '../useCoverGlow'

export function Backdrop({ src, className }: { src: string | null | undefined; className: string }) {
  const glow = useCoverGlow(src)
  return <div className={`${className} ${glow ? 'is-ready' : ''}`} style={glow ? { background: glow } : undefined} />
}
