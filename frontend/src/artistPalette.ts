import { useEffect, useState } from 'react'
import { cluster } from './coverLines'
import type { Rgb } from './coverLines'
import { loadPixels } from './coverTheme'

const cache = new Map<string, Rgb[] | null>()

export function useCombinedCenters(urls: string[]): Rgb[] | null {
  const key = urls.join('\n')
  const [, setReady] = useState<string | null>(null)

  useEffect(() => {
    if (!key || cache.has(key)) {
      return
    }
    let cancelled = false
    Promise.all(key.split('\n').map(loadPixels)).then((results) => {
      const colors: Rgb[] = []
      for (const pixels of results) {
        if (!pixels) {
          continue
        }
        for (let i = 0; i < pixels.length; i += 4) {
          colors.push([pixels[i], pixels[i + 1], pixels[i + 2]])
        }
      }
      cache.set(key, colors.length > 0 ? cluster(colors).centers : null)
      if (!cancelled) {
        setReady(key)
      }
    })
    return () => {
      cancelled = true
    }
  }, [key])

  return key ? cache.get(key) ?? null : null
}
