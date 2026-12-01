import { useState } from 'react'
import { Link } from 'react-router-dom'
import type { ArtistExternal, ExternalRelease } from '../api'
import { Cover } from './Cover'
import { Icon } from './Icon'

const TYPE_LABELS: Record<string, string> = {
  Album: 'Альбом',
  EP: 'EP',
  Single: 'Сингл',
  Broadcast: 'Эфир',
  Other: 'Другое',
}

const SECONDARY_LABELS: Record<string, string> = {
  Live: 'лайв',
  Remix: 'ремиксы',
  Compilation: 'сборник',
  'Mixtape/Street': 'микстейп',
  Soundtrack: 'саундтрек',
  Demo: 'демо',
}

const BIO_COLLAPSED = 420

export function ArtistFacts({ info }: { info: ArtistExternal }) {
  const facts: string[] = []
  if (info.country) {
    facts.push(info.country)
  }
  if (info.begin) {
    facts.push(info.type === 'Person' ? `род. ${info.begin}` : `с ${info.begin}${info.end ? ` по ${info.end}` : ''}`)
  }
  if (facts.length === 0 && (info.genres ?? []).length === 0) {
    return null
  }
  return (
    <div className="artist-facts">
      {facts.length > 0 && <span className="artist-facts__text">{facts.join(' · ')}</span>}
      {(info.genres ?? []).map((genre) => (
        <span key={genre} className="chip artist-facts__genre">
          {genre}
        </span>
      ))}
    </div>
  )
}

export function ArtistAbout({ info, refreshing, onRefresh }: { info: ArtistExternal; refreshing: boolean; onRefresh: () => void }) {
  const [expanded, setExpanded] = useState(false)
  const bio = info.bio
  const links = info.links ?? []
  if (!bio && links.length === 0) {
    return null
  }
  const long = !!bio && bio.text.length > BIO_COLLAPSED
  return (
    <section className="artist-panel artist-about">
      <div className="section-header">
        <h2>Об артисте</h2>
        <div className="artist-about__source">
          {bio?.url && (
            <a href={bio.url} target="_blank" rel="noreferrer">
              Википедия
            </a>
          )}
          {info.fetched_at && <span>обновлено {ago(info.fetched_at)}</span>}
          <button className="artist-about__refresh" onClick={onRefresh} disabled={refreshing} title="Обновить из MusicBrainz и Википедии">
            {refreshing ? 'Обновляю…' : 'Обновить'}
          </button>
        </div>
      </div>
      {bio && (
        <p className={`artist-about__bio ${long && !expanded ? 'artist-about__bio--clamped' : ''}`}>
          {bio.text}
          {long && (
            <button className="artist-about__more" onClick={() => setExpanded((value) => !value)}>
              {expanded ? 'Свернуть' : 'Читать дальше'}
            </button>
          )}
        </p>
      )}
      {links.length > 0 && (
        <div className="artist-about__links">
          {links.map((link) => (
            <a key={link.url} href={link.url} target="_blank" rel="noreferrer" className="chip">
              {link.label}
            </a>
          ))}
        </div>
      )}
    </section>
  )
}

function ago(timestamp: number): string {
  const minutes = Math.floor((Date.now() / 1000 - timestamp) / 60)
  if (minutes < 1) {
    return 'только что'
  }
  if (minutes < 60) {
    return `${minutes} мин назад`
  }
  const hours = Math.floor(minutes / 60)
  if (hours < 24) {
    return `${hours} ч назад`
  }
  return `${Math.floor(hours / 24)} дн назад`
}

export function MissingReleases({ artist, releases }: { artist: string; releases: ExternalRelease[] }) {
  const missing = releases.filter((release) => !release.owned).sort((a, b) => (b.year ?? 0) - (a.year ?? 0))
  if (missing.length === 0) {
    return null
  }
  const groups = [
    { title: 'Альбомы', items: missing.filter((r) => r.type === 'Album') },
    { title: 'EP', items: missing.filter((r) => r.type === 'EP') },
    { title: 'Синглы и другое', items: missing.filter((r) => r.type !== 'Album' && r.type !== 'EP') },
  ].filter((group) => group.items.length > 0)

  return (
    <section className="missing">
      <div className="section-header">
        <h2>Нет в библиотеке</h2>
        <span className="muted small">по данным MusicBrainz · {missing.length}</span>
      </div>
      {groups.map((group) => (
        <div key={group.title} className="missing__group">
          <h3 className="missing__title">{group.title}</h3>
          <div className="missing__row">
            {group.items.map((release) => (
              <MissingCard key={release.id} artist={artist} release={release} />
            ))}
          </div>
        </div>
      ))}
    </section>
  )
}

function MissingCard({ artist, release }: { artist: string; release: ExternalRelease }) {
  const query = new URLSearchParams({ q: `${artist} ${release.title}`, tab: 'ytm' })
  const kind = [TYPE_LABELS[release.type ?? ''] ?? release.type, ...release.secondary.map((s) => SECONDARY_LABELS[s] ?? s.toLowerCase())]
    .filter(Boolean)
    .join(', ')
  return (
    <Link to={`/search?${query.toString()}`} className="missing-card" title="Найти в YouTube Music">
      <div className="missing-card__art">
        <Cover src={`/api/mb/cover/${release.id}`} title={release.title} />
        <span className="missing-card__find">
          <Icon name="search" size={18} />
        </span>
      </div>
      <div className="missing-card__title">{release.title}</div>
      <div className="missing-card__sub">
        {release.year ? `${release.year} · ` : ''}
        {kind}
      </div>
    </Link>
  )
}
