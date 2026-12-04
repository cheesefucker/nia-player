import { Navigate, NavLink, Route, Routes, useLocation } from 'react-router-dom'
import { useCoverThemeRoot } from './coverTheme'
import { Icon } from './components/Icon'
import { InstallBanner } from './components/InstallBanner'
import { PlayerBar } from './components/PlayerBar'
import { AlbumPage } from './pages/AlbumPage'
import { AlbumsPage } from './pages/AlbumsPage'
import { ArtistPage } from './pages/ArtistPage'
import { ArtistsPage } from './pages/ArtistsPage'
import { DownloadsPage } from './pages/DownloadsPage'
import { HomePage } from './pages/HomePage'
import { SettingsPage } from './pages/SettingsPage'
import { YtmAlbumPage } from './pages/YtmAlbumPage'
import { YtmArtistPage } from './pages/YtmArtistPage'
import { t } from './i18n'

const NAV = [
  { to: '/', label: t('Главная'), icon: 'home' },
  { to: '/albums', label: t('Альбомы'), icon: 'albums' },
  { to: '/artists', label: t('Артисты'), icon: 'artists' },
  { to: '/downloads', label: t('Загрузки'), icon: 'download' },
  { to: '/settings', label: t('Настройки'), icon: 'settings' },
]

export default function App() {
  const location = useLocation()
  useCoverThemeRoot()
  return (
    <div className="app">
      <nav className="sidebar">
        <div className="logo">
          <img className="logo__dot" src="/logo.svg" alt="" />
          <span>
            ponos <span className="logo__sub">music</span>
          </span>
        </div>
        {NAV.map((item) => (
          <NavLink key={item.to} to={item.to} end={item.to === '/'} className="nav-link">
            <Icon name={item.icon} />
            <span>{item.label}</span>
          </NavLink>
        ))}
      </nav>

      <main className="content">
        <InstallBanner />
        <div key={location.pathname} className="route">
        <Routes>
          <Route path="/" element={<HomePage />} />
          <Route path="/search" element={<SearchRedirect />} />
          <Route path="/albums" element={<AlbumsPage />} />
          <Route path="/albums/:id" element={<AlbumPage />} />
          <Route path="/artists" element={<ArtistsPage />} />
          <Route path="/artists/:id" element={<ArtistPage />} />
          <Route path="/ytm/artist/:id" element={<YtmArtistPage />} />
          <Route path="/ytm/album/:id" element={<YtmAlbumPage />} />
          <Route path="/downloads" element={<DownloadsPage />} />
          <Route path="/settings" element={<SettingsPage />} />
        </Routes>
        </div>
      </main>

      <PlayerBar />
    </div>
  )
}

function SearchRedirect() {
  const location = useLocation()
  return <Navigate to={`/${location.search}`} replace />
}
