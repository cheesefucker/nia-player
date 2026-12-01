import { Fragment } from 'react'
import { Link, useParams } from 'react-router-dom'
import { api, formatLongDuration } from '../api'
import type { Edition } from '../api'
import { Cover } from '../components/Cover'
import { Icon } from '../components/Icon'
import { TrackList } from '../components/TrackList'
import { usePlayer } from '../player/PlayerContext'
import { useFetch } from '../useFetch'

export function AlbumPage() {
  const { id = '' } = useParams()
  const { playTracks, addToQueue, playNext } = usePlayer()
  const album = useFetch(() => api.album(id), [id])

  if (album.error) {
    return <div className="page muted">Альбом не найден</div>
  }
  if (!album.data) {
    return <div className="page" />
  }
  const data = album.data
  const formats = [...new Set(data.tracks.map((t) => t.format.toUpperCase()))].join(', ')

  return (
    <div className="page">
      <header className="detail-header">
        <Cover albumId={data.id} version={data.cover_v} hasCover={data.has_cover} title={data.title} className="detail-header__cover" />
        <div className="detail-header__meta">
          <span className="eyebrow">Альбом</span>
          <h1>{data.title}</h1>
          <p>
            {data.artists.length > 0 ? (
              data.artists.map((artist, i) => (
                <Fragment key={artist.id}>
                  {i > 0 && (i === data.artists.length - 1 ? ' & ' : ', ')}
                  <Link to={`/artists/${artist.id}`} className="strong-link">{artist.name}</Link>
                </Fragment>
              ))
            ) : (
              <span className="strong-link">{data.artist}</span>
            )}
            {data.year ? ` · ${data.year}` : ''} · {data.track_count} треков · {formatLongDuration(data.duration)} · {formats}
          </p>
          {data.editions.length > 1 && (
            <div className="editions">
              <span className="muted small">Издания:</span>
              {data.editions.map((edition) => (
                <Link
                  key={edition.id}
                  to={`/albums/${edition.id}`}
                  className={`chip ${edition.id === data.id ? 'chip--active' : ''}`}
                  title={edition.title}
                >
                  {editionLabel(edition)}
                </Link>
              ))}
            </div>
          )}
          <div className="actions">
            <button className="button button--accent" onClick={() => playTracks(data.tracks)}>
              <Icon name="play" /> Играть
            </button>
            <button className="button" onClick={() => playTracks([...data.tracks].sort(() => Math.random() - 0.5))}>
              <Icon name="shuffle" /> Вперемешку
            </button>
            <button className="button" onClick={() => playNext(data.tracks)}>Следующим</button>
            <button className="button" onClick={() => addToQueue(data.tracks)}>
              <Icon name="plus" /> В очередь
            </button>
          </div>
        </div>
      </header>
      <TrackList tracks={data.tracks} />
    </div>
  )
}

function editionLabel(edition: Edition): string {
  const parts = [edition.formats ?? '?']
  if (edition.bit_depth && edition.bit_depth > 16) {
    parts.push(`${edition.bit_depth}/${Math.round((edition.sample_rate ?? 44100) / 1000)}`)
  }
  parts.push(`${edition.track_count} тр.`)
  const suffix = edition.title.match(/[(\[]([^)\]]+)[)\]]\s*$/)
  if (suffix) {
    parts.unshift(suffix[1])
  }
  return parts.join(' · ')
}
