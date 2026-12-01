import { CoverRemapContext } from '../coverRemap'
import type { Rgb } from '../coverLines'
import { MiniCover } from './MiniCover'

const TILES = 24

export function ArtistMosaic({ covers, centers }: { covers: string[]; centers: Rgb[] | null }) {
  if (covers.length === 0 || !centers) {
    return null
  }
  const tiles = Array.from({ length: TILES }, (_, i) => covers[(i * 7 + Math.floor(i / covers.length)) % covers.length])
  return (
    <CoverRemapContext.Provider value={centers}>
      <div className="artist-mosaic" aria-hidden="true">
        <div className="artist-mosaic__grid">
          {tiles.map((src, i) => (
            <div key={i} className="artist-mosaic__cell">
              <MiniCover src={src} className="artist-mosaic__tile" />
            </div>
          ))}
        </div>
      </div>
    </CoverRemapContext.Provider>
  )
}
