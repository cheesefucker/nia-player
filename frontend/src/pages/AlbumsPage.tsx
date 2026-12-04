import { useState } from 'react'
import { api, coverUrl } from '../api'
import { AlbumGrid } from '../components/AlbumCard'
import { ArtistMosaic } from '../components/ArtistMosaic'
import { useFetch } from '../useFetch'
import { t } from '../i18n'

const SORTS = [
  { id: 'added', label: t('Новые') },
  { id: 'artist', label: t('Артист') },
  { id: 'title', label: t('Название') },
  { id: 'year', label: t('Год') },
]

export function AlbumsPage() {
  const [sort, setSort] = useState('added')
  const albums = useFetch(() => api.albums(sort, 5000), [sort])
  const recent = useFetch(() => api.albums('added', 16), [])
  const mosaic = (recent.data ?? []).filter((a) => a.has_cover).map((a) => coverUrl(a.id, a.cover_v)).filter((url): url is string => url !== null)

  return (
    <div className="page mosaic-page">
      <ArtistMosaic covers={mosaic} />
      <div className="section-header">
        <h1>
          {t('Альбомы')} {albums.data && <span className="count">{albums.data.length}</span>}
        </h1>
        <div className="chips">
          {SORTS.map((s) => (
            <button key={s.id} className={`chip ${sort === s.id ? 'chip--active' : ''}`} onClick={() => setSort(s.id)}>
              {s.label}
            </button>
          ))}
        </div>
      </div>
      {albums.data && <AlbumGrid key={sort} albums={albums.data} pop stylized />}
    </div>
  )
}
