import { useState } from 'react'
import { Link, useParams } from 'react-router-dom'
import { api, coverUrl, formatLongDuration } from '../api'
import type { Album, Track } from '../api'
import { AlbumCard } from '../components/AlbumCard'
import { ArtistAbout, ArtistFacts, MissingReleases } from '../components/ArtistExternal'
import { ArtistMosaic } from '../components/ArtistMosaic'
import { Cover } from '../components/Cover'
import { Icon } from '../components/Icon'
import { TrackList } from '../components/TrackList'
import { usePlayer } from '../player/PlayerContext'
import { COVER_SEPARATOR, THEME_PRIORITY, useCoverTheme } from '../coverTheme'
import { useFetch } from '../useFetch'

const FRESH_TRACKS = 10
const PER_ALBUM = 2

export function ArtistPage() {
  const { id = '' } = useParams()
  const { playTracks } = usePlayer()
  const artist = useFetch(() => api.artist(id), [id])
  const tracks = useFetch(() => api.artistTracks(id), [id])
  const [refreshKey, setRefreshKey] = useState(0)
  const external = useFetch(() => api.artistExternal(id, refreshKey > 0), [id, refreshKey])
  const own = artist.data ? artist.data.albums.filter((a) => a.has_cover) : []
  const source = own.length > 0 ? own : artist.data ? artist.data.appears_on.filter((a) => a.has_cover) : []
  const covers = source.map((a) => coverUrl(a.id, a.cover_v)).filter((url): url is string => url !== null)
  useCoverTheme(covers.length > 0 ? covers.join(COVER_SEPARATOR) : null, THEME_PRIORITY.page)

  if (!artist.data) {
    return <div className="page" />
  }
  const data = artist.data
  const all = [...data.albums, ...data.appears_on]
  const years = all.map((a) => a.year).filter((year): year is number => !!year)
  const firstYear = years.length > 0 ? Math.min(...years) : null
  const lastYear = years.length > 0 ? Math.max(...years) : null
  const trackCount = tracks.data?.length ?? data.albums.reduce((sum, a) => sum + a.track_count, 0)
  const duration = tracks.data ? tracks.data.reduce((sum, t) => sum + (t.duration ?? 0), 0) : data.albums.reduce((sum, a) => sum + a.duration, 0)
  const latest = newest(data.albums.length > 0 ? data.albums : data.appears_on)
  const fresh = freshTracks(tracks.data ?? [], all)
  const info = external.data?.available ? external.data : null

  const playAll = (shuffle: boolean) => {
    const list: Track[] = tracks.data ?? []
    playTracks(shuffle ? [...list].sort(() => Math.random() - 0.5) : list)
  }

  const playAlbum = async (album: Album) => {
    const details = await api.album(album.id)
    playTracks(details.tracks)
  }

  return (
    <div className="page cover-theme artist-page">
      <ArtistMosaic covers={covers} />
      <section className="artist-hero">
        <div className="artist-hero__main">
          <span className="eyebrow">Артист</span>
          <h1 className="artist-hero__name">{data.name}</h1>
          {info && <ArtistFacts info={info} />}
          <div className="artist-stats">
            <Stat value={data.albums.length} label={plural(data.albums.length, 'альбом', 'альбома', 'альбомов')} />
            <Stat value={trackCount} label={plural(trackCount, 'трек', 'трека', 'треков')} />
            <Stat value={formatLongDuration(duration)} label="музыки" />
            {firstYear && lastYear && <Stat value={firstYear === lastYear ? `${firstYear}` : `${firstYear}–${lastYear}`} label="годы" />}
          </div>
          <div className="actions">
            <button className="button button--accent button--large" onClick={() => playAll(false)} disabled={!tracks.data}>
              <Icon name="play" /> Играть всё
            </button>
            <button className="button button--large" onClick={() => playAll(true)} disabled={!tracks.data}>
              <Icon name="shuffle" /> Вперемешку
            </button>
          </div>
        </div>
        {latest && (
          <Link to={`/albums/${latest.id}`} className="artist-latest">
            <Cover albumId={latest.id} version={latest.cover_v} hasCover={latest.has_cover} title={latest.title} className="artist-latest__cover" />
            <div className="artist-latest__meta">
              <span className="eyebrow">Последний релиз</span>
              <strong>{latest.title}</strong>
              <span className="muted small">
                {latest.year ? `${latest.year} · ` : ''}
                {latest.track_count} {plural(latest.track_count, 'трек', 'трека', 'треков')} · {formatLongDuration(latest.duration)}
              </span>
            </div>
            <button
              className="artist-latest__play"
              aria-label="Играть"
              onClick={(event) => {
                event.preventDefault()
                playAlbum(latest)
              }}
            >
              <Icon name="play" size={22} />
            </button>
          </Link>
        )}
      </section>

      {info && <ArtistAbout info={info} refreshing={external.loading} onRefresh={() => setRefreshKey((key) => key + 1)} />}

      {fresh.length > 0 && (
        <section className="artist-panel">
          <div className="section-header">
            <h2>Свежие треки</h2>
          </div>
          <div className="artist-panel__columns">
            <TrackList tracks={fresh.slice(0, Math.ceil(fresh.length / 2))} showAlbum showCover />
            <TrackList tracks={fresh.slice(Math.ceil(fresh.length / 2))} showAlbum showCover />
          </div>
        </section>
      )}

      {data.albums.length > 0 && <Discography title="Дискография" albums={data.albums} />}
      {info?.releases && <MissingReleases artist={data.name} releases={info.releases} />}
      {data.appears_on.length > 0 && <Discography title="Участвует в" albums={data.appears_on} />}
    </div>
  )
}

function Stat({ value, label }: { value: number | string; label: string }) {
  return (
    <div className="artist-stat">
      <span className="artist-stat__value">{value}</span>
      <span className="artist-stat__label">{label}</span>
    </div>
  )
}

function Discography({ title, albums }: { title: string; albums: Album[] }) {
  const groups = new Map<string, Album[]>()
  for (const album of [...albums].sort((a, b) => (b.year ?? 0) - (a.year ?? 0))) {
    const key = album.year ? `${album.year}` : '—'
    groups.set(key, [...(groups.get(key) ?? []), album])
  }
  return (
    <section className="discography">
      <div className="section-header">
        <h2>{title}</h2>
        <span className="muted small">{albums.length}</span>
      </div>
      <div className="discography__track">
        {[...groups.entries()].map(([year, items]) => (
          <div key={year} className="discography__year">
            <div className="discography__label">{year}</div>
            <div className="discography__albums">
              {items.map((album) => (
                <AlbumCard key={album.id} album={album} showArtist={title !== 'Дискография'} />
              ))}
            </div>
          </div>
        ))}
      </div>
    </section>
  )
}

function newest(albums: Album[]): Album | null {
  if (albums.length === 0) {
    return null
  }
  return [...albums].sort((a, b) => (b.year ?? 0) - (a.year ?? 0) || b.added_at - a.added_at)[0]
}

function freshTracks(tracks: Track[], albums: Album[]): Track[] {
  const years = new Map(albums.map((a) => [a.id, a.year ?? 0]))
  const taken = new Map<number, number>()
  return tracks
    .map((track, order) => ({ track, order, year: years.get(track.album_id) ?? 0 }))
    .sort((a, b) => b.year - a.year || a.order - b.order)
    .filter(({ track }) => {
      const count = taken.get(track.album_id) ?? 0
      taken.set(track.album_id, count + 1)
      return count < PER_ALBUM
    })
    .slice(0, FRESH_TRACKS)
    .map((entry) => entry.track)
}

function plural(count: number, one: string, few: string, many: string): string {
  const mod10 = count % 10
  const mod100 = count % 100
  if (mod10 === 1 && mod100 !== 11) {
    return one
  }
  if (mod10 >= 2 && mod10 <= 4 && (mod100 < 12 || mod100 > 14)) {
    return few
  }
  return many
}
