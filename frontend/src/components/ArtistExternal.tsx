import { useState } from 'react'
import { Link } from 'react-router-dom'
import type { ArtistExternal, ExternalRelease } from '../api'
import { Cover } from './Cover'
import { Icon } from './Icon'
import { t, tf } from '../i18n'

const TYPE_LABELS: Record<string, string> = {
  Album: t('Альбом'),
  EP: 'EP',
  Single: t('Сингл'),
  Broadcast: t('Эфир'),
  Other: t('Другое'),
}

const SECONDARY_LABELS: Record<string, string> = {
  Live: t('лайв'),
  Remix: t('ремиксы'),
  Compilation: t('сборник'),
  'Mixtape/Street': t('микстейп'),
  Soundtrack: t('саундтрек'),
  Demo: t('демо'),
}

const BIO_COLLAPSED = 420

export function ArtistFacts({ info }: { info: ArtistExternal }) {
  const facts: string[] = []
  if (info.country) {
    facts.push(info.country)
  }
  if (info.begin) {
    facts.push(info.type === 'Person' ? tf('род. {}', info.begin) : info.end ? tf('с {} по {}', info.begin, info.end) : tf('с {}', info.begin))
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
        <h2>{t('Об артисте')}</h2>
        <div className="artist-about__source">
          {bio?.url && (
            <a href={bio.url} target="_blank" rel="noreferrer">
              {t('Википедия')}
            </a>
          )}
          {info.fetched_at && <span>{tf('обновлено {}', ago(info.fetched_at))}</span>}
          <button className="artist-about__refresh" onClick={onRefresh} disabled={refreshing} title={t('Обновить из MusicBrainz и Википедии')}>
            {refreshing ? t('Обновляю…') : t('Обновить')}
          </button>
        </div>
      </div>
      {bio && (
        <p className={`artist-about__bio ${long && !expanded ? 'artist-about__bio--clamped' : ''}`}>
          {bio.text}
          {long && (
            <button className="artist-about__more" onClick={() => setExpanded((value) => !value)}>
              {expanded ? t('Свернуть') : t('Читать дальше')}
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
    return t('только что')
  }
  if (minutes < 60) {
    return tf('{} мин назад', minutes)
  }
  const hours = Math.floor(minutes / 60)
  if (hours < 24) {
    return tf('{} ч назад', hours)
  }
  return tf('{} дн назад', Math.floor(hours / 24))
}

export function MissingReleases({ artist, releases, collapsed }: { artist: string; releases: ExternalRelease[]; collapsed: number }) {
  const [expanded, setExpanded] = useState(false)
  const missing = releases.filter((release) => !release.owned).sort((a, b) => (b.year ?? 0) - (a.year ?? 0))
  if (missing.length === 0) {
    return null
  }
  const shown = expanded ? missing : missing.slice(0, collapsed)
  return (
    <section className="discography">
      <div className="section-header">
        <h2>{t('Нет в библиотеке')}</h2>
        <span className="muted small">{t('по данным MusicBrainz')} · {missing.length}</span>
      </div>
      <div className="discography__list">
        {shown.map((release) => (
          <MissingLine key={release.id} artist={artist} release={release} />
        ))}
      </div>
      {missing.length > collapsed && (
        <button className="artist-panel__toggle" onClick={() => setExpanded((value) => !value)}>
          {expanded ? t('Свернуть') : tf('Показать все {}', missing.length)}
          <Icon name={expanded ? 'up' : 'down'} size={16} />
        </button>
      )}
    </section>
  )
}

function MissingLine({ artist, release }: { artist: string; release: ExternalRelease }) {
  const query = new URLSearchParams({ q: `${artist} ${release.title}`, tab: 'ytm' })
  const kind = [TYPE_LABELS[release.type ?? ''] ?? release.type, ...release.secondary.map((s) => SECONDARY_LABELS[s] ?? s.toLowerCase())]
    .filter(Boolean)
    .join(', ')
  return (
    <Link to={`/?${query.toString()}`} className="discography__item" title={t('Найти в YouTube Music')}>
      <Cover src={`/api/mb/cover/${release.id}`} title={release.title} className="discography__cover" />
      <div className="discography__meta">
        <strong>{release.title}</strong>
        <span className="muted small">{[release.year ? `${release.year}` : null, kind || null].filter(Boolean).join(' · ')}</span>
      </div>
      <span className="discography__find">
        <Icon name="search" size={18} />
      </span>
    </Link>
  )
}
