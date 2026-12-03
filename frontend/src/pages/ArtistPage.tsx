import { useState } from 'react'
import { Link, useParams } from 'react-router-dom'
import { api, coverUrl, formatLongDuration } from '../api'
import type { Album, Track } from '../api'
import { Cover } from '../components/Cover'
import { ArtistAbout, ArtistFacts, MissingReleases } from '../components/ArtistExternal'
import { ArtistMosaic } from '../components/ArtistMosaic'
import { Icon } from '../components/Icon'
import { TrackList } from '../components/TrackList'
import { usePlayer } from '../player/PlayerContext'
import { NEUTRAL_THEME, THEME_PRIORITY, useCoverTheme } from '../coverTheme'
import { useFetch } from '../useFetch'

const POPULAR_COLLAPSED = 5
const ALBUMS_COLLAPSED = 6
const TRANSLIT: Record<string, string> = {
  а: 'a', б: 'b', в: 'v', г: 'g', д: 'd', е: 'e', ё: 'e', ж: 'zh', з: 'z', и: 'i', й: 'y', к: 'k', л: 'l', м: 'm',
  н: 'n', о: 'o', п: 'p', р: 'r', с: 's', т: 't', у: 'u', ф: 'f', х: 'h', ц: 'c', ч: 'ch', ш: 'sh', щ: 'sch',
  ъ: '', ы: 'y', ь: '', э: 'e', ю: 'yu', я: 'ya',
}

export function ArtistPage() {
  const { id = '' } = useParams()
  const { playTracks } = usePlayer()
  const artist = useFetch(() => api.artist(id), [id])
  const tracks = useFetch(() => api.artistTracks(id), [id])
  const [refreshKey, setRefreshKey] = useState(0)
  const external = useFetch(() => api.artistExternal(id, refreshKey > 0), [id, refreshKey])
  const artistName = artist.data?.name ?? ''
  const top = useFetch(() => (artistName ? api.artistTop(artistName) : Promise.resolve({ titles: [] })), [artistName])
  const own = artist.data ? artist.data.albums.filter((a) => a.has_cover) : []
  const source = own.length > 0 ? own : artist.data ? artist.data.appears_on.filter((a) => a.has_cover) : []
  const covers = source.map((a) => coverUrl(a.id, a.cover_v)).filter((url): url is string => url !== null)
  useCoverTheme(NEUTRAL_THEME, THEME_PRIORITY.page)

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
  const popular = byPopularity(tracks.data ?? [], top.data?.titles ?? [])
  const info = external.data?.available ? external.data : null

  const playAll = (shuffle: boolean) => {
    const list: Track[] = tracks.data ?? []
    playTracks(shuffle ? [...list].sort(() => Math.random() - 0.5) : list)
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
      </section>

      {info && <ArtistAbout info={info} refreshing={external.loading} onRefresh={() => setRefreshKey((key) => key + 1)} />}

      {popular.length > 0 && <PopularTracks tracks={popular} />}

      {data.albums.length > 0 && <Discography title="Альбомы" albums={data.albums} />}
      {data.appears_on.length > 0 && <Discography title="Участвует в" albums={data.appears_on} showArtist />}
      {info?.releases && <MissingReleases artist={data.name} releases={info.releases} collapsed={ALBUMS_COLLAPSED} />}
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

function Discography({ title, albums, showArtist = false }: { title: string; albums: Album[]; showArtist?: boolean }) {
  const [expanded, setExpanded] = useState(false)
  const sorted = [...albums].sort((a, b) => (b.year ?? 0) - (a.year ?? 0) || b.added_at - a.added_at)
  const shown = expanded ? sorted : sorted.slice(0, ALBUMS_COLLAPSED)
  return (
    <section className="discography">
      <div className="section-header">
        <h2>{title}</h2>
        <span className="muted small">{albums.length}</span>
      </div>
      <div className="discography__list">
        {shown.map((album) => (
          <Link key={album.id} to={`/albums/${album.id}`} className="discography__item">
            <Cover albumId={album.id} version={album.cover_v} hasCover={album.has_cover} title={album.title} className="discography__cover" />
            <div className="discography__meta">
              <strong>{album.title}</strong>
              <span className="muted small">
                {[
                  showArtist ? album.artist : null,
                  album.year ? `${album.year}` : null,
                  album.track_count ? `${album.track_count} ${plural(album.track_count, 'трек', 'трека', 'треков')}` : null,
                  album.duration ? formatLongDuration(album.duration) : null,
                ]
                  .filter(Boolean)
                  .join(' · ')}
              </span>
            </div>
          </Link>
        ))}
      </div>
      {sorted.length > ALBUMS_COLLAPSED && (
        <button className="artist-panel__toggle" onClick={() => setExpanded((value) => !value)}>
          {expanded ? 'Свернуть' : `Показать все ${sorted.length}`}
          <Icon name={expanded ? 'up' : 'down'} size={16} />
        </button>
      )}
    </section>
  )
}

function PopularTracks({ tracks }: { tracks: Track[] }) {
  const [expanded, setExpanded] = useState(false)
  const shown = expanded ? tracks : tracks.slice(0, POPULAR_COLLAPSED)
  return (
    <section className="artist-panel">
      <div className="section-header">
        <h2>Популярные треки</h2>
        <span className="muted small">{tracks.length}</span>
      </div>
      <TrackList tracks={shown} showAlbum showCover />
      {tracks.length > POPULAR_COLLAPSED && (
        <button className="artist-panel__toggle" onClick={() => setExpanded((value) => !value)}>
          {expanded ? 'Свернуть' : `Показать все ${tracks.length}`}
          <Icon name={expanded ? 'up' : 'down'} size={16} />
        </button>
      )}
    </section>
  )
}

function titleKey(title: string): string {
  const base = title
    .toLowerCase()
    .normalize('NFKC')
    .replace(/[([{][^)\]}]*[)\]}]/g, ' ')
    .replace(/\s(feat|ft)\.?\s.*$/, '')
  const key = Array.from(base, (ch) => TRANSLIT[ch] ?? ch)
    .join('')
    .replace(/[^\p{L}\p{N}]/gu, '')
  if (key) {
    return key
  }
  return Array.from(title.toLowerCase(), (ch) => TRANSLIT[ch] ?? ch).join('').replace(/[^\p{L}\p{N}]/gu, '')
}

function byPopularity(tracks: Track[], titles: string[]): Track[] {
  const ranks = new Map<string, number>()
  titles.forEach((title, index) => {
    const key = titleKey(title)
    if (key && !ranks.has(key)) {
      ranks.set(key, index)
    }
  })
  const seen = new Set<string>()
  return tracks
    .map((track, order) => ({ track, order, key: titleKey(track.title) }))
    .filter(({ key }) => {
      if (!ranks.has(key)) {
        return true
      }
      if (seen.has(key)) {
        return false
      }
      seen.add(key)
      return true
    })
    .sort((a, b) => (ranks.get(a.key) ?? Infinity) - (ranks.get(b.key) ?? Infinity) || a.order - b.order)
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
