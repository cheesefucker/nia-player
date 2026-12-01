import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from 'react'
import type { ReactNode } from 'react'
import { api, streamUrl, trackCover } from '../api'
import type { Quality, Track } from '../api'

type RepeatMode = 'off' | 'all' | 'one'

interface PlayerState {
  queue: Track[]
  index: number
  current: Track | null
  playing: boolean
  shuffle: boolean
  repeat: RepeatMode
  volume: number
  quality: Quality
  playTracks: (tracks: Track[], startIndex?: number) => void
  playAt: (index: number) => void
  playNext: (tracks: Track[]) => void
  addToQueue: (tracks: Track[]) => void
  removeAt: (index: number) => void
  toggle: () => void
  next: () => void
  prev: () => void
  seek: (seconds: number) => void
  setVolume: (volume: number) => void
  toggleShuffle: () => void
  cycleRepeat: () => void
  setQuality: (quality: Quality) => void
  radioLoading: boolean
  radioError: string | null
  startRadio: (track: Track) => Promise<void>
}

interface PlayerTime {
  position: number
  duration: number
}

const STORAGE_KEY = 'ponos.player.v2'

const PlayerContext = createContext<PlayerState | null>(null)
const PlayerTimeContext = createContext<PlayerTime>({ position: 0, duration: 0 })

interface Persisted {
  queue: Track[]
  index: number
  volume: number
  quality: Quality
  repeat: RepeatMode
}

function loadPersisted(): Partial<Persisted> {
  try {
    return JSON.parse(localStorage.getItem(STORAGE_KEY) ?? '{}') as Partial<Persisted>
  } catch {
    return {}
  }
}

function shuffled<T>(items: T[]): T[] {
  const result = [...items]
  for (let i = result.length - 1; i > 0; i--) {
    const j = Math.floor(Math.random() * (i + 1))
    ;[result[i], result[j]] = [result[j], result[i]]
  }
  return result
}

export function PlayerProvider({ children }: { children: ReactNode }) {
  const persisted = useMemo(loadPersisted, [])
  const audioRef = useRef<HTMLAudioElement>(new Audio())
  const loadedTrackRef = useRef<string | null>(null)
  const unshuffledRef = useRef<Track[] | null>(null)

  const [queue, setQueue] = useState<Track[]>(persisted.queue ?? [])
  const [index, setIndex] = useState(persisted.index ?? 0)
  const [playing, setPlaying] = useState(false)
  const [shuffle, setShuffle] = useState(false)
  const [repeat, setRepeat] = useState<RepeatMode>(persisted.repeat ?? 'off')
  const [volume, setVolumeState] = useState(persisted.volume ?? 1)
  const [quality, setQualityState] = useState<Quality>(persisted.quality ?? 'original')
  const [time, setTime] = useState<PlayerTime>({ position: 0, duration: 0 })
  const [radioLoading, setRadioLoading] = useState(false)
  const [radioError, setRadioError] = useState<string | null>(null)
  const autoplayRef = useRef(false)
  const fallbackDurationRef = useRef(0)

  const current = queue[index] ?? null
  fallbackDurationRef.current = current?.duration ?? 0

  useEffect(() => {
    const data: Persisted = { queue, index, volume, quality, repeat }
    localStorage.setItem(STORAGE_KEY, JSON.stringify(data))
  }, [queue, index, volume, quality, repeat])

  useEffect(() => {
    audioRef.current.volume = volume
  }, [volume])

  useEffect(() => {
    const audio = audioRef.current
    if (!current) {
      audio.removeAttribute('src')
      loadedTrackRef.current = null
      return
    }
    const source = streamUrl(current, quality)
    if (loadedTrackRef.current === source) {
      return
    }
    loadedTrackRef.current = source
    audio.src = source
    setTime({ position: 0, duration: current.duration ?? 0 })
    if (autoplayRef.current) {
      audio.play().catch(() => setPlaying(false))
    }
  }, [current, quality])

  const advance = useCallback(
    (direction: 1 | -1, fromEnded: boolean) => {
      if (queue.length === 0) {
        return
      }
      if (fromEnded && repeat === 'one') {
        audioRef.current.currentTime = 0
        audioRef.current.play().catch(() => setPlaying(false))
        return
      }
      const target = index + direction
      if (target >= queue.length) {
        if (repeat === 'all') {
          autoplayRef.current = true
          setIndex(0)
        } else if (fromEnded) {
          setPlaying(false)
        }
        return
      }
      if (target < 0) {
        audioRef.current.currentTime = 0
        return
      }
      autoplayRef.current = true
      setIndex(target)
    },
    [index, queue.length, repeat],
  )

  const advanceRef = useRef(advance)
  useEffect(() => {
    advanceRef.current = advance
  }, [advance])

  useEffect(() => {
    const audio = audioRef.current
    const onTime = () => {
      setTime({
        position: audio.currentTime,
        duration: isFinite(audio.duration) && audio.duration > 0 ? audio.duration : fallbackDurationRef.current,
      })
    }
    const onPlay = () => setPlaying(true)
    const onPause = () => setPlaying(false)
    const onEnded = () => advanceRef.current(1, true)
    const onError = () => {
      setPlaying(false)
      window.setTimeout(() => advanceRef.current(1, true), 1500)
    }
    audio.addEventListener('timeupdate', onTime)
    audio.addEventListener('durationchange', onTime)
    audio.addEventListener('play', onPlay)
    audio.addEventListener('pause', onPause)
    audio.addEventListener('ended', onEnded)
    audio.addEventListener('error', onError)
    return () => {
      audio.removeEventListener('timeupdate', onTime)
      audio.removeEventListener('durationchange', onTime)
      audio.removeEventListener('play', onPlay)
      audio.removeEventListener('pause', onPause)
      audio.removeEventListener('ended', onEnded)
      audio.removeEventListener('error', onError)
    }
  }, [])

  const playTracks = useCallback((tracks: Track[], startIndex = 0) => {
    if (tracks.length === 0) {
      return
    }
    unshuffledRef.current = null
    setShuffle(false)
    autoplayRef.current = true
    loadedTrackRef.current = null
    setQueue(tracks)
    setIndex(startIndex)
  }, [])

  const playAt = useCallback((target: number) => {
    autoplayRef.current = true
    loadedTrackRef.current = null
    setIndex(target)
  }, [])

  const playNext = useCallback(
    (tracks: Track[]) => {
      setQueue((items) => [...items.slice(0, index + 1), ...tracks, ...items.slice(index + 1)])
    },
    [index],
  )

  const addToQueue = useCallback((tracks: Track[]) => {
    setQueue((items) => [...items, ...tracks])
  }, [])

  const removeAt = useCallback(
    (target: number) => {
      if (target === index) {
        return
      }
      setQueue((items) => items.filter((_, i) => i !== target))
      if (target < index) {
        setIndex((i) => i - 1)
      }
    },
    [index],
  )

  const toggle = useCallback(() => {
    const audio = audioRef.current
    if (!current) {
      return
    }
    if (audio.paused) {
      autoplayRef.current = true
      audio.play().catch(() => setPlaying(false))
    } else {
      audio.pause()
    }
  }, [current])

  const next = useCallback(() => advance(1, false), [advance])

  const prev = useCallback(() => {
    if (audioRef.current.currentTime > 3) {
      audioRef.current.currentTime = 0
      return
    }
    advance(-1, false)
  }, [advance])

  const seek = useCallback((seconds: number) => {
    audioRef.current.currentTime = seconds
    setTime((t) => ({ ...t, position: seconds }))
  }, [])

  const setVolume = useCallback((nextVolume: number) => {
    setVolumeState(Math.min(1, Math.max(0, nextVolume)))
  }, [])

  const toggleShuffle = useCallback(() => {
    if (!current) {
      setShuffle((s) => !s)
      return
    }
    if (shuffle && unshuffledRef.current) {
      const original = unshuffledRef.current
      const originalIndex = original.findIndex((t) => t.id === current.id)
      setQueue(original)
      setIndex(Math.max(0, originalIndex))
      unshuffledRef.current = null
      setShuffle(false)
      return
    }
    unshuffledRef.current = queue
    const rest = shuffled(queue.filter((_, i) => i !== index))
    setQueue([current, ...rest])
    setIndex(0)
    setShuffle(true)
  }, [current, index, queue, shuffle])

  const cycleRepeat = useCallback(() => {
    setRepeat((mode) => (mode === 'off' ? 'all' : mode === 'all' ? 'one' : 'off'))
  }, [])

  const startRadio = useCallback(
    async (seed: Track) => {
      setRadioLoading(true)
      setRadioError(null)
      try {
        const { tracks } = await api.radio(seed)
        if (tracks.length === 0) {
          throw new Error('YouTube Music ничего не предложил')
        }
        const playingSeed = current && current.id === seed.id && !audioRef.current.paused
        if (playingSeed) {
          setQueue([current, ...tracks.filter((t) => t.id !== seed.id && t.video_id !== seed.video_id)])
          setIndex(0)
          unshuffledRef.current = null
          setShuffle(false)
        } else {
          playTracks(tracks, 0)
        }
      } catch (e) {
        setRadioError((e as Error).message)
      } finally {
        setRadioLoading(false)
      }
    },
    [current, playTracks],
  )

  const setQuality = useCallback((nextQuality: Quality) => {
    autoplayRef.current = !audioRef.current.paused
    setQualityState(nextQuality)
  }, [])

  useEffect(() => {
    if (!('mediaSession' in navigator) || !current) {
      return
    }
    const cover = trackCover(current)
    navigator.mediaSession.metadata = new MediaMetadata({
      title: current.title,
      artist: current.artist,
      album: current.album,
      artwork: cover ? [{ src: new URL(cover, location.origin).href, sizes: '512x512' }] : [],
    })
    navigator.mediaSession.setActionHandler('play', toggle)
    navigator.mediaSession.setActionHandler('pause', toggle)
    navigator.mediaSession.setActionHandler('nexttrack', next)
    navigator.mediaSession.setActionHandler('previoustrack', prev)
    navigator.mediaSession.setActionHandler('seekto', (details) => {
      if (details.seekTime !== undefined) {
        seek(details.seekTime)
      }
    })
  }, [current, toggle, next, prev, seek])

  useEffect(() => {
    if ('mediaSession' in navigator) {
      navigator.mediaSession.playbackState = playing ? 'playing' : 'paused'
    }
  }, [playing])

  const state = useMemo<PlayerState>(
    () => ({
      queue, index, current, playing, shuffle, repeat, volume, quality,
      playTracks, playAt, playNext, addToQueue, removeAt, toggle, next, prev, seek, setVolume,
      toggleShuffle, cycleRepeat, setQuality, radioLoading, radioError, startRadio,
    }),
    [
      queue, index, current, playing, shuffle, repeat, volume, quality,
      playTracks, playAt, playNext, addToQueue, removeAt, toggle, next, prev, seek, setVolume,
      toggleShuffle, cycleRepeat, setQuality, radioLoading, radioError, startRadio,
    ],
  )

  return (
    <PlayerContext.Provider value={state}>
      <PlayerTimeContext.Provider value={time}>{children}</PlayerTimeContext.Provider>
    </PlayerContext.Provider>
  )
}

export function usePlayer(): PlayerState {
  const context = useContext(PlayerContext)
  if (!context) {
    throw new Error('usePlayer must be used inside PlayerProvider')
  }
  return context
}

export function usePlayerTime(): PlayerTime {
  return useContext(PlayerTimeContext)
}
