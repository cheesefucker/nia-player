import { Link } from 'react-router-dom'
import { api, formatLongDuration } from '../api'
import { AlbumGrid } from '../components/AlbumCard'
import { Cover } from '../components/Cover'
import { Icon } from '../components/Icon'
import { usePlayer } from '../player/PlayerContext'
import { useFetch } from '../useFetch'

export function HomePage() {
  const { playTracks } = usePlayer()
  const stats = useFetch(api.stats, [])
  const recent = useFetch(() => api.albums('added', 30), [])
  const artists = useFetch(api.artists, [])
  const topArtists = [...(artists.data ?? [])].sort((a, b) => (b.album_count ?? 0) - (a.album_count ?? 0)).slice(0, 24)

  const playRandom = async () => {
    playTracks(await api.randomTracks(100))
  }

  return (
    <div className="page">
      <section className="hero">
        <div>
          <span className="eyebrow">Библиотека</span>
          <h1>Твоя музыка</h1>
        </div>
        <button className="button button--accent button--large" onClick={playRandom}>
          <Icon name="dice" /> Случайный микс
        </button>
      </section>

      {stats.data && (
        <div className="stat-tiles">
          <div className="stat-tile">
            <strong>{stats.data.artists}</strong>
            <span>артистов</span>
          </div>
          <div className="stat-tile">
            <strong>{stats.data.albums}</strong>
            <span>альбомов</span>
          </div>
          <div className="stat-tile">
            <strong>{stats.data.tracks}</strong>
            <span>треков</span>
          </div>
          <div className="stat-tile">
            <strong>{formatLongDuration(stats.data.duration)}</strong>
            <span>музыки</span>
          </div>
          <div className="stat-tile">
            <strong>{(stats.data.size / 1024 ** 3).toFixed(1)} ГБ</strong>
            <span>{stats.data.duplicates > 0 ? `${stats.data.duplicates} дублей скрыто` : 'на диске'}</span>
          </div>
        </div>
      )}

      <section>
        <div className="section-header">
          <h2>Недавно добавленные</h2>
          <Link to="/albums" className="muted small">Все альбомы</Link>
        </div>
        {recent.data && <AlbumGrid albums={recent.data} clamp />}
        {recent.data?.length === 0 && (
          <p className="muted">
            Библиотека пустая. Проверь папку с музыкой в <Link to="/settings">настройках</Link>.
          </p>
        )}
      </section>

      {topArtists.length > 0 && (
        <section>
          <div className="section-header">
            <h2>Артисты</h2>
            <Link to="/artists" className="muted small">Все артисты</Link>
          </div>
          <div className="artist-row">
            {topArtists.map((artist) => (
              <Link key={artist.id} to={`/artists/${artist.id}`} className="artist-card">
                <Cover albumId={artist.cover_album_id} version={artist.cover_v} hasCover={!!artist.cover_album_id} title={artist.name} className="artist-card__image" />
                <div className="artist-card__name">{artist.name}</div>
                <div className="artist-card__sub">{artist.album_count} альб.</div>
              </Link>
            ))}
          </div>
        </section>
      )}
    </div>
  )
}
