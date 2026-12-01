import { useState } from 'react'
import { api } from '../api'
import { AlbumGrid } from '../components/AlbumCard'
import { useFetch } from '../useFetch'

const SORTS = [
  { id: 'added', label: 'Новые' },
  { id: 'artist', label: 'Артист' },
  { id: 'title', label: 'Название' },
  { id: 'year', label: 'Год' },
]

export function AlbumsPage() {
  const [sort, setSort] = useState('added')
  const albums = useFetch(() => api.albums(sort, 5000), [sort])

  return (
    <div className="page">
      <div className="section-header">
        <h1>
          Альбомы {albums.data && <span className="count">{albums.data.length}</span>}
        </h1>
        <div className="chips">
          {SORTS.map((s) => (
            <button key={s.id} className={`chip ${sort === s.id ? 'chip--active' : ''}`} onClick={() => setSort(s.id)}>
              {s.label}
            </button>
          ))}
        </div>
      </div>
      {albums.data && <AlbumGrid key={sort} albums={albums.data} pop />}
    </div>
  )
}
