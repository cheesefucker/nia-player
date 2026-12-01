import { useParams } from 'react-router-dom'
import { api, remoteImage } from '../api'
import { Icon } from '../components/Icon'
import { TrackList } from '../components/TrackList'
import { YtmAlbumGrid, YtmArtistRow } from '../components/Ytm'
import { usePlayer } from '../player/PlayerContext'
import { THEME_PRIORITY, useCoverTheme } from '../coverTheme'
import { useFetch } from '../useFetch'

export function YtmArtistPage() {
  const { id = '' } = useParams()
  const { playTracks, startRadio } = usePlayer()
  const artist = useFetch(() => api.ytmArtist(id), [id])
  useCoverTheme(artist.data?.thumbnail ? remoteImage(artist.data.thumbnail) : null, THEME_PRIORITY.page)

  if (artist.error) {
    return <div className="page notice notice--error">{artist.error}</div>
  }
  if (!artist.data) {
    return <div className="page muted">Загружаю из YouTube Music…</div>
  }
  const data = artist.data

  return (
    <div className="page">
      <header
        className="ytm-hero"
        style={data.thumbnail ? { backgroundImage: `linear-gradient(to top, var(--bg) 5%, rgb(14 14 17 / 0.3)), url(${remoteImage(data.thumbnail)})` } : undefined}
      >
        <span className="eyebrow">Артист · YouTube Music</span>
        <h1>{data.name}</h1>
        {data.monthly_listeners && <p className="muted">{data.monthly_listeners} слушателей в месяц</p>}
        <div className="actions">
          {data.songs.length > 0 && (
            <button className="button button--accent" onClick={() => playTracks(data.songs)}>
              <Icon name="play" /> Популярное
            </button>
          )}
          {data.songs.length > 0 && (
            <button className="button" onClick={() => startRadio(data.songs[0])}>
              <Icon name="radio" /> Радио артиста
            </button>
          )}
        </div>
      </header>

      {data.songs.length > 0 && (
        <section>
          <h2>Популярные треки</h2>
          <TrackList tracks={data.songs} showAlbum showCover />
        </section>
      )}

      {data.albums.length > 0 && (
        <section>
          <h2>Альбомы</h2>
          <YtmAlbumGrid albums={data.albums} showArtist={false} />
        </section>
      )}

      {data.singles.length > 0 && (
        <section>
          <h2>Синглы и EP</h2>
          <YtmAlbumGrid albums={data.singles} showArtist={false} />
        </section>
      )}

      {data.related.length > 0 && (
        <section>
          <h2>Похожие артисты</h2>
          <YtmArtistRow artists={data.related} />
        </section>
      )}

      {data.description && (
        <section>
          <h2>Об артисте</h2>
          <p className="muted ytm-description">{data.description}</p>
        </section>
      )}
    </div>
  )
}
