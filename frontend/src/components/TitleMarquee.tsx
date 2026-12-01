import { useLayoutEffect, useRef, useState } from 'react'
import type { CSSProperties } from 'react'

const SPEED = 60

export function TitleMarquee({ title }: { title: string }) {
  const rootRef = useRef<HTMLDivElement>(null)
  const probeRef = useRef<HTMLSpanElement>(null)
  const [layout, setLayout] = useState({ copies: 4, duration: 48 })

  useLayoutEffect(() => {
    const measure = () => {
      const root = rootRef.current
      const probe = probeRef.current
      if (!root || !probe) {
        return
      }
      const width = Math.max(1, probe.getBoundingClientRect().width)
      const half = Math.max(2, Math.ceil(root.clientWidth / width) + 1)
      const copies = half % 2 === 0 ? half : half + 1
      setLayout({ copies: copies * 2, duration: (width * copies) / SPEED })
    }
    measure()
    window.addEventListener('resize', measure)
    document.fonts?.ready.then(measure)
    return () => {
      window.removeEventListener('resize', measure)
    }
  }, [title])

  return (
    <div ref={rootRef} className="now-playing__marquee" aria-hidden="true">
      <span ref={probeRef} className="now-playing__marquee-probe">
        {title}
      </span>
      <div key={`${title}-${layout.copies}`} className="now-playing__marquee-track" style={{ '--marquee-duration': `${layout.duration}s` } as CSSProperties}>
        {Array.from({ length: layout.copies }, (_, copy) => (
          <span key={copy}>{title}</span>
        ))}
      </div>
    </div>
  )
}
