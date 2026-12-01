import { useEffect, useState } from 'react'

export function useExitTransition(open: boolean, duration: number): { mounted: boolean; closing: boolean } {
  const [mounted, setMounted] = useState(open)

  if (open && !mounted) {
    setMounted(true)
  }

  useEffect(() => {
    if (open) {
      return
    }
    const timer = window.setTimeout(() => setMounted(false), duration)
    return () => {
      window.clearTimeout(timer)
    }
  }, [open, duration])

  return { mounted: open || mounted, closing: !open && mounted }
}
