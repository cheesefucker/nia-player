import { useLayoutEffect, useRef, useState } from 'react'

const LINE_REPETITIONS = 6
const MIN_LINES = 30
const LINE_GAP = 0.95

export function AlbumWall({ text }: { text: string }) {
  const rootRef = useRef<HTMLDivElement>(null)
  const [lines, setLines] = useState(0)

  useLayoutEffect(() => {
    const root = rootRef.current
    if (!root) {
      return
    }
    const measure = () => {
      const fontSize = parseFloat(getComputedStyle(root).fontSize)
      const rowHeight = fontSize * LINE_GAP
      setLines(Math.max(MIN_LINES, Math.ceil(root.clientHeight / rowHeight) + 1))
    }
    measure()
    window.addEventListener('resize', measure)
    document.fonts?.ready.then(measure)
    return () => {
      window.removeEventListener('resize', measure)
    }
  }, [])

  if (!text.trim()) {
    return null
  }

  const line = Array.from({ length: LINE_REPETITIONS }, () => text).join('  ·  ')

  return (
    <div ref={rootRef} className="now-playing__wall" aria-hidden="true">
      {Array.from({ length: lines }, (_, i) => (
        <div key={i} className="now-playing__wall__line">
          {line}
        </div>
      ))}
    </div>
  )
}
