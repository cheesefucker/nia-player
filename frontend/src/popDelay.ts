import type { CSSProperties } from 'react'

const MAX_DELAY = 600

export function popDelay(): CSSProperties {
  return { '--pop-delay': `${Math.round(Math.random() * MAX_DELAY)}ms` } as CSSProperties
}
