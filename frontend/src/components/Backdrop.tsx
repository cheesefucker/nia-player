import type { CSSProperties } from 'react'
import { useCoverLines } from '../coverLines'

export function Backdrop({ src, className }: { src: string | null | undefined; className: string }) {
  const lines = useCoverLines(src)
  const style = lines ? ({ '--lines': `url(${lines})` } as CSSProperties) : undefined
  return <div className={`${className} cover-lines ${lines ? 'is-ready' : ''}`} style={style} />
}
