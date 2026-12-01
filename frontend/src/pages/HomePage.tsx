import { Link } from 'react-router-dom'
import { api, formatLongDuration } from '../api'
import { AlbumGrid } from '../components/AlbumCard'
import { Icon } from '../components/Icon'
import { usePlayer } from '../player/PlayerContext'
import { useFetch } from '../useFetch'

export function HomePage() {
  const { playTracks } = usePlayer()
  const stats = useFetch(api.stats, [])
  const recent = useFetch(() => api.albums('added', 12), [])

  const playRandom = async () => {
    playTracks(await api.randomTracks(100))
  }

  return (
    <div className="page">
      <section className="hero">
        <div>
          <h1>Твоя музыка</h1>
          {stats.data && (
            <p className="muted">
              {stats.data.artists} артистов · {stats.data.albums} альбомов · {stats.data.tracks} треков ·{' '}
              {formatLongDuration(stats.data.duration)} · {(stats.data.size / 1024 ** 3).toFixed(1)} ГБ
              {stats.data.duplicates > 0 ? ` · ${stats.data.duplicates} дублей скрыто` : ''}
            </p>
          )}
        </div>
        <button className="button button--accent" onClick={playRandom}>
          <Icon name="dice" /> Случайный микс
        </button>
      </section>

      <section>
        <div className="section-header">
          <h2>Недавно добавленные</h2>
          <Link to="/albums" className="muted">Все альбомы</Link>
        </div>
        {recent.data && <AlbumGrid albums={recent.data} />}
        {recent.data?.length === 0 && (
          <p className="muted">
            Библиотека пустая. Проверь папку с музыкой в <Link to="/settings">настройках</Link>.
          </p>
        )}
      </section>
    </div>
  )
}
