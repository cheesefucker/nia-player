import { MiniCover } from './MiniCover'

const TILES = 24

export function ArtistMosaic({ covers }: { covers: string[] }) {
  if (covers.length === 0) {
    return null
  }
  const tiles = Array.from({ length: TILES }, (_, i) => covers[(i * 7 + Math.floor(i / covers.length)) % covers.length])
  return (
    <div className="artist-mosaic" aria-hidden="true">
      <div className="artist-mosaic__grid">
        {tiles.map((src, i) => (
          <div key={i} className="artist-mosaic__cell">
            <MiniCover src={src} className="artist-mosaic__tile" native always />
          </div>
        ))}
      </div>
    </div>
  )
}
