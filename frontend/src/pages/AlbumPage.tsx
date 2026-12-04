import { Fragment } from 'react'
import { Link, useParams } from 'react-router-dom'
import { api, coverUrl, formatLongDuration } from '../api'
import type { Edition } from '../api'
import { AlbumGrid } from '../components/AlbumCard'
import { Backdrop } from '../components/Backdrop'
import { Cover } from '../components/Cover'
import { Icon } from '../components/Icon'
import { TrackList } from '../components/TrackList'
import { usePlayer } from '../player/PlayerContext'
import { useCoverLines } from '../coverLines'
import { CoverRemapContext } from '../coverRemap'
import { THEME_PRIORITY, useCoverTheme } from '../coverTheme'
import { useFetch } from '../useFetch'
import { t, tf, tn } from '../i18n'

export function AlbumPage() {
  const { id = '' } = useParams()
  const { playTracks, addToQueue, playNext } = usePlayer()
  const album = useFetch(() => api.album(id), [id])
  const artistId = album.data ? album.data.artists[0]?.id ?? album.data.artist_id : null
  const artist = useFetch(() => (artistId ? api.artist(artistId) : Promise.resolve(null)), [artistId])
  const pageCover = album.data?.has_cover ? coverUrl(album.data.id, album.data.cover_v) : null
  useCoverTheme(pageCover, THEME_PRIORITY.page)
  const pageLines = useCoverLines(pageCover)

  if (album.error) {
    return <div className="page muted">{t('Альбом не найден')}</div>
  }
  if (!album.data) {
    return <div className="page" />
  }
  const data = album.data
  const formats = [...new Set(data.tracks.map((t) => t.format.toUpperCase()))].join(', ')
  const cover = data.has_cover ? coverUrl(data.id, data.cover_v) : null
  const more = (artist.data?.albums ?? []).filter((a) => a.id !== data.id)

  return (
    <div className="page cover-theme">
      <Backdrop src={cover} className="page-backdrop" coveredByNowPlaying />
      <header className="detail-header">
        <Cover albumId={data.id} version={data.cover_v} hasCover={data.has_cover} title={data.title} className="detail-header__cover" />
        <div className="detail-header__meta">
          <span className="eyebrow">{t('Альбом')}</span>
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
            {data.year ? ` · ${data.year}` : ''} · {tn('{} треков', data.track_count)} · {formatLongDuration(data.duration)} · {formats}
          </p>
          {data.editions.length > 1 && (
            <div className="editions">
              <span className="muted small">{t('Издания:')}</span>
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
              <Icon name="play" /> {t('Играть')}
            </button>
            <button className="button" onClick={() => playTracks([...data.tracks].sort(() => Math.random() - 0.5))}>
              <Icon name="shuffle" /> {t('Вперемешку')}
            </button>
            <button className="button" onClick={() => playNext(data.tracks)}>
              <Icon name="next" size={16} /> {t('Следующим')}
            </button>
            <button className="button" onClick={() => addToQueue(data.tracks)}>
              <Icon name="plus" /> {t('В очередь')}
            </button>
          </div>
        </div>
      </header>
      <TrackList tracks={data.tracks} header />
      {more.length > 0 && artist.data && (
        <section className="more-section">
          <div className="section-header">
            <h2>{tf('Ещё от {}', artist.data.name)}</h2>
            <Link to={`/artists/${artist.data.id}`} className="muted small">{t('Все альбомы')}</Link>
          </div>
          <CoverRemapContext.Provider value={pageLines?.centers ?? null}>
            <AlbumGrid albums={more} showArtist={false} />
          </CoverRemapContext.Provider>
        </section>
      )}
    </div>
  )
}

function editionLabel(edition: Edition): string {
  const parts = [edition.formats ?? '?']
  if (edition.bit_depth && edition.bit_depth > 16) {
    parts.push(`${edition.bit_depth}/${Math.round((edition.sample_rate ?? 44100) / 1000)}`)
  }
  parts.push(tf('{} тр.', edition.track_count))
  const suffix = edition.title.match(/[(\[]([^)\]]+)[)\]]\s*$/)
  if (suffix) {
    parts.unshift(suffix[1])
  }
  return parts.join(' · ')
}
