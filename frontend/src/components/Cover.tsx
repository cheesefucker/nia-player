import { useState } from 'react'
import { coverUrl } from '../api'

interface CoverProps {
  albumId?: number | null
  version?: string | null
  src?: string | null
  hasCover?: number | boolean
  title?: string
  className?: string
}

export function Cover({ albumId, version, src, hasCover = true, title = '', className = '' }: CoverProps) {
  const [failed, setFailed] = useState(false)
  const url = src ?? (hasCover ? coverUrl(albumId, version) : null)
  if (!url || failed) {
    const letter = title.trim().charAt(0).toUpperCase() || '♪'
    return (
      <div className={`cover cover--empty ${className}`}>
        <span>{letter}</span>
      </div>
    )
  }
  return <img className={`cover ${className}`} src={url} alt="" loading="lazy" onError={() => setFailed(true)} />
}
