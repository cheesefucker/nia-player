import { useState } from 'react'
import { artistPhotoUrl, coverUrl } from '../api'
import { MiniCover } from './MiniCover'

interface ArtistArtProps {
  id: number
  name: string
  hasPhoto?: boolean
  coverAlbumId?: number | null
  coverVersion?: string | null
  stylized?: boolean
}

function nameHue(name: string): number {
  let hash = 0
  for (const ch of name) {
    hash = (hash * 31 + ch.codePointAt(0)!) >>> 0
  }
  return hash % 360
}

function initials(name: string): string {
  const words = name
    .replace(/[^\p{L}\p{N}\s]/gu, ' ')
    .split(/\s+/)
    .filter(Boolean)
  if (words.length === 0) {
    return '♪'
  }
  if (words.length === 1) {
    return Array.from(words[0]).slice(0, 2).join('').toUpperCase()
  }
  return (Array.from(words[0])[0] + Array.from(words[1])[0]).toUpperCase()
}

export function ArtistPlaceholder({ name }: { name: string }) {
  const hue = nameHue(name)
  return (
    <div className="cover artist-placeholder" style={{ ['--hue' as string]: hue }}>
      <svg className="artist-placeholder__figure" viewBox="0 0 100 100" aria-hidden="true">
        <circle cx="50" cy="40" r="17" />
        <path d="M14 100c0-21 16-35 36-35s36 14 36 35z" />
      </svg>
      <span className="artist-placeholder__initials">{initials(name)}</span>
    </div>
  )
}

export function ArtistArt({ id, name, hasPhoto, coverAlbumId, coverVersion, stylized = false }: ArtistArtProps) {
  const [failed, setFailed] = useState(false)
  const [loaded, setLoaded] = useState(false)
  const url = hasPhoto && !failed ? artistPhotoUrl(id) : coverAlbumId ? coverUrl(coverAlbumId, coverVersion) : null
  if (!url) {
    return <ArtistPlaceholder name={name} />
  }
  return (
    <>
      <img
        className={`cover ${loaded ? 'is-loaded' : ''}`}
        src={url}
        alt=""
        loading="lazy"
        onLoad={() => setLoaded(true)}
        onError={() => {
          if (hasPhoto && !failed) {
            setLoaded(false)
            setFailed(true)
          }
        }}
      />
      {stylized && <MiniCover src={url} native />}
    </>
  )
}
