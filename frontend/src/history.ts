const STORAGE_KEY = 'ponos.history'
const LIMIT = 100

export function readHistory(): number[] {
  try {
    const stored = JSON.parse(localStorage.getItem(STORAGE_KEY) ?? '[]')
    return Array.isArray(stored) ? stored.filter((id): id is number => typeof id === 'number') : []
  } catch {
    return []
  }
}

export function recordAlbum(albumId: number): void {
  const history = readHistory()
  if (history[0] === albumId) {
    return
  }
  localStorage.setItem(STORAGE_KEY, JSON.stringify([albumId, ...history.filter((id) => id !== albumId)].slice(0, LIMIT)))
}
