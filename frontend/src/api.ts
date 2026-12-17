import { t, tf, tm } from './i18n'
export interface Track {
  id: number
  source?: 'local' | 'youtube'
  video_id?: string
  thumbnail?: string | null
  ytm_album_id?: string | null
  ytm_artist_id?: string | null
  bit_depth?: number | null
  duplicate_of?: number | null
  title: string
  artist: string
  track_no: number | null
  disc_no: number | null
  duration: number | null
  format: string
  bitrate: number | null
  sample_rate: number | null
  album_id: number
  album: string
  has_cover: number
  cover_v?: string
  album_artist_id: number
  album_artist: string
}

export interface Album {
  id: number
  title: string
  year: number | null
  has_cover: number
  cover_v?: string
  added_at: number
  artist_id: number
  artist: string
  track_count: number
  duration: number
  edition_count?: number
}

export interface ArtistRef {
  id: number
  name: string
}

export interface Edition {
  id: number
  title: string
  year: number | null
  is_primary: number
  track_count: number
  formats: string | null
  bit_depth: number | null
  sample_rate: number | null
}

export interface AlbumDetails extends Album {
  tracks: Track[]
  artists: ArtistRef[]
  editions: Edition[]
}

export interface Artist {
  id: number
  name: string
  album_count?: number
  cover_album_id: number | null
  cover_v?: string | null
  has_photo?: boolean
}

export interface ArtistDetails {
  id: number
  name: string
  mbid: string | null
  albums: Album[]
  appears_on: Album[]
}

export interface ExternalRelease {
  id: string
  title: string
  type: string | null
  secondary: string[]
  year: number | null
  owned: boolean
}

export interface ArtistExternal {
  available: boolean
  type?: string | null
  country?: string | null
  begin_area?: string | null
  begin?: number | null
  end?: number | null
  genres?: string[]
  links?: { label: string; url: string }[]
  bio?: { text: string; url: string | null; lang: string } | null
  releases?: ExternalRelease[]
  fetched_at?: number
}

export interface MbStatus {
  running: boolean
  processed: number
  total: number
  matched: number
  albums: number
  checked: number
  errors: string[]
}

export interface SearchResult {
  artists: Artist[]
  albums: Album[]
  tracks: Track[]
}

export interface Stats {
  artists: number
  albums: number
  tracks: number
  duplicates: number
  duration: number
  size: number
}

export interface ScanStatus {
  running: boolean
  started_at: number | null
  finished_at: number | null
  processed: number
  total: number
  added: number
  updated: number
  removed: number
  errors: string[]
}

export interface Download {
  id: number
  source: 'torrent' | 'soulseek' | 'youtube'
  ref: string
  title: string
  status: 'queued' | 'downloading' | 'importing' | 'done' | 'error'
  progress: number
  size: number | null
  speed: number | null
  eta: number | null
  error: string | null
  library_dir: string | null
  created_at: number
  finished_at: number | null
}

export interface SoulseekStatus {
  ok: boolean
  error?: string
  connected?: boolean
  logged_in?: boolean
  connecting?: boolean
  state?: string
  username?: string | null
}

export interface SourcesStatus {
  qbittorrent: { ok: boolean; version?: string; error?: string }
  soulseek?: SoulseekStatus
}

export interface SoulseekCandidate {
  username: string
  directory: string
  name: string
  parent: string
  track_count: number
  size: number
  duration: number
  format: string
  bitrate: number | null
  bit_depth: number | null
  sample_rate: number | null
  free_slot: boolean
  upload_speed: number
  queue_length: number
  tracks: string[]
  score: number
  in_library: boolean
}

export interface SoulseekSearch {
  id: string
  complete: boolean
  response_count: number
  results: SoulseekCandidate[]
}

export interface YtmArtistCard {
  browse_id: string
  name: string
  thumbnail: string | null
}

export interface YtmAlbumCard {
  browse_id: string
  title: string
  artist: string
  year: string | null
  type: string | null
  thumbnail: string | null
}

export interface YtmSearch {
  artists: YtmArtistCard[]
  albums: YtmAlbumCard[]
  songs: Track[]
}

export interface YtmArtist {
  browse_id: string
  name: string
  description: string | null
  thumbnail: string | null
  monthly_listeners: string | null
  albums: YtmAlbumCard[]
  singles: YtmAlbumCard[]
  songs: Track[]
  related: YtmArtistCard[]
}

export interface YtmAlbum {
  browse_id: string
  title: string
  type: string | null
  year: string | null
  artist: string
  artist_browse_id: string | null
  thumbnail: string | null
  duration: number | null
  tracks: Track[]
  local_count: number
}

export type Quality = 'original' | 'high' | 'low'

async function parse<T>(response: Response): Promise<T> {
  if (!response.ok) {
    let message = `${response.status} ${response.statusText}`
    try {
      const body = await response.json()
      if (body.detail) {
        message = typeof body.detail === 'string' ? body.detail : JSON.stringify(body.detail)
      }
    } catch {
      // body is not json
    }
    throw new Error(tm(message))
  }
  return response.json() as Promise<T>
}

async function get<T>(path: string): Promise<T> {
  return parse<T>(await fetch(path))
}

async function post<T>(path: string, body?: unknown): Promise<T> {
  const response = await fetch(path, {
    method: 'POST',
    headers: body === undefined ? undefined : { 'Content-Type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  return parse<T>(response)
}

export const api = {
  stats: () => get<Stats>('/api/stats'),
  albums: (sort = 'added', limit = 500) => get<Album[]>(`/api/albums?sort=${sort}&limit=${limit}`),
  album: (id: number | string) => get<AlbumDetails>(`/api/albums/${id}`),
  artists: () => get<Artist[]>('/api/artists'),
  artist: (id: number | string) => get<ArtistDetails>(`/api/artists/${id}`),
  search: (q: string) => get<SearchResult>(`/api/search?q=${encodeURIComponent(q)}`),
  randomTracks: (limit = 50) => get<Track[]>(`/api/tracks/random?limit=${limit}`),
  artistTracks: (id: number | string) => get<Track[]>(`/api/artists/${id}/tracks`),
  artistTop: (name: string) => get<{ titles: string[] }>(`/api/artist-top?name=${encodeURIComponent(name)}`),
  artistExternal: (id: number | string, refresh = false) => get<ArtistExternal>(`/api/artists/${id}/external${refresh ? '?refresh=true' : ''}`),
  musicbrainzStatus: () => get<MbStatus>('/api/musicbrainz/status'),
  musicbrainzSync: (force = false) => post<{ started: boolean }>(`/api/musicbrainz/sync?force=${force}`),
  scanStatus: () => get<ScanStatus>('/api/library/status'),
  startScan: (full = false) => post<{ started: boolean }>(`/api/library/scan?full=${full}`),
  downloads: () => get<Download[]>('/api/downloads'),
  addMagnet: (magnet: string) => post<Download>('/api/downloads/magnet', { magnet }),
  addTorrentFile: async (file: File) => {
    const form = new FormData()
    form.append('file', file)
    return parse<Download>(await fetch('/api/downloads/torrent', { method: 'POST', body: form }))
  },
  deleteDownload: async (id: number) => parse<{ deleted: boolean }>(await fetch(`/api/downloads/${id}`, { method: 'DELETE' })),
  soulseekConnect: (username: string, password: string) =>
    post<SoulseekStatus>('/api/soulseek/connect', { username, password }),
  soulseekDisconnect: () => post<SoulseekStatus>('/api/soulseek/disconnect'),
  soulseekSearch: (query: string) => post<{ id: string }>('/api/soulseek/search', { query }),
  soulseekResults: (id: string) => get<SoulseekSearch>(`/api/soulseek/search/${id}`),
  soulseekDownload: (candidate: SoulseekCandidate, title?: string) =>
    post<Download>('/api/soulseek/download', { username: candidate.username, directory: candidate.directory, title }),
  radio: (track: Track) =>
    post<{ video_id: string; tracks: Track[] }>(
      '/api/radio',
      isYoutube(track)
        ? { video_id: track.video_id }
        : { track_id: track.id },
    ),
  youtubeDownload: (track: Track) =>
    post<Download>('/api/youtube/download', {
      video_id: track.video_id,
      title: track.title,
      artist: track.artist,
      album: track.album,
      thumbnail: track.thumbnail,
    }),
  ytmSearch: (q: string) => get<YtmSearch>(`/api/ytm/search?q=${encodeURIComponent(q)}`),
  ytmArtist: (id: string) => get<YtmArtist>(`/api/ytm/artist/${id}`),
  ytmAlbum: (id: string) => get<YtmAlbum>(`/api/ytm/album/${id}`),
  ytmAlbumDownload: (id: string) => post<Download>(`/api/ytm/album/${id}/download`),
  sourcesStatus: () => get<SourcesStatus>('/api/sources/status'),
}

export function artistPhotoUrl(artistId: number): string {
  return `/api/artists/${artistId}/photo`
}

export function coverUrl(albumId: number | null | undefined, version?: string | null): string | null {
  if (!albumId) {
    return null
  }
  return version ? `/api/albums/${albumId}/cover?v=${version}` : `/api/albums/${albumId}/cover`
}

export function streamUrl(track: Track, quality: Quality): string {
  if (track.source === 'youtube' && track.video_id) {
    return `/api/youtube/${track.video_id}/stream`
  }
  return `/api/tracks/${track.id}/stream?quality=${quality}`
}

export function remoteImage(url: string | null | undefined): string | null {
  return url ? `/api/ytm/image?url=${encodeURIComponent(url)}` : null
}

export function isYoutube(track: Track | null | undefined): boolean {
  return track?.source === 'youtube'
}

export function trackCover(track: Track): string | null {
  if (isYoutube(track)) {
    return remoteImage(track.thumbnail)
  }
  return track.has_cover ? coverUrl(track.album_id, track.cover_v) : null
}

export function formatDuration(seconds: number | null | undefined): string {
  if (!seconds || !isFinite(seconds)) {
    return '0:00'
  }
  const total = Math.floor(seconds)
  const h = Math.floor(total / 3600)
  const m = Math.floor((total % 3600) / 60)
  const s = (total % 60).toString().padStart(2, '0')
  return h > 0 ? `${h}:${m.toString().padStart(2, '0')}:${s}` : `${m}:${s}`
}

export function formatLongDuration(seconds: number): string {
  const hours = Math.floor(seconds / 3600)
  const minutes = Math.round((seconds % 3600) / 60)
  return hours > 0 ? tf('{} ч {} мин', hours, minutes) : tf('{} мин', minutes)
}

export function formatBytes(bytes: number | null | undefined): string {
  if (!bytes) {
    return tf('{} Б', 0)
  }
  const units = [t('Б'), t('КБ'), t('МБ'), t('ГБ'), t('ТБ')]
  let size = bytes
  let unit = 0
  while (size >= 1024 && unit < units.length - 1) {
    size /= 1024
    unit++
  }
  return `${size.toFixed(size >= 100 || unit === 0 ? 0 : 1)} ${units[unit]}`
}

export function trackQuality(track: Track): string[] {
  if (isYoutube(track)) {
    return ['YouTube']
  }
  const parts = [track.format.toUpperCase()]
  if (track.bit_depth && track.bit_depth > 16) {
    parts.push(`${track.bit_depth} bit`)
  }
  if (track.sample_rate) {
    parts.push(`${(track.sample_rate / 1000).toFixed(1).replace('.0', '')} kHz`)
  }
  if (track.bitrate) {
    parts.push(`${track.bitrate} kbps`)
  }
  return parts
}
