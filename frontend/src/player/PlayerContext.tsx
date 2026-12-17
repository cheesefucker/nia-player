import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from 'react'
import type { ReactNode } from 'react'
import { api, isYoutube, streamUrl, trackCover } from '../api'
import type { Quality, Track } from '../api'
import { connectAnalyser } from '../audioAnalyser'
import { recordAlbum } from '../history'
import { t } from '../i18n'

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
  sleepMinutes: number | null
  sleepRemaining: number
  setSleepTimer: (minutes: number | null) => void
  playTracks: (tracks: Track[], startIndex?: number) => void
  playAt: (index: number) => void
  playNext: (tracks: Track[]) => void
  addToQueue: (tracks: Track[]) => void
  removeAt: (index: number) => void
  moveAt: (from: number, to: number) => void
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

const STORAGE_KEY = 'nia.player.v2'
const RESUME_KEY = 'nia.player.resume'
const RESUME_SAVE_INTERVAL = 2000
const SLEEP_FADE_SECONDS = 15

export const SLEEP_PRESETS = [15, 30, 45, 60, 90]

const PlayerContext = createContext<PlayerState | null>(null)
const PlayerTimeContext = createContext<PlayerTime>({ position: 0, duration: 0 })

interface Persisted {
  queue: Track[]
  index: number
  volume: number
  quality: Quality
  repeat: RepeatMode
  shuffle: boolean
}

interface Resume {
  key: string
  position: number
  playing: boolean
}

function trackKey(track: Track | null): string | null {
  return track ? `${track.source ?? 'local'}:${track.video_id ?? track.id}` : null
}

function loadResume(): Resume | null {
  try {
    const resume = JSON.parse(localStorage.getItem(RESUME_KEY) ?? 'null') as Resume | null
    return resume && typeof resume.key === 'string' && typeof resume.position === 'number' ? resume : null
  } catch {
    return null
  }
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

function resumeOnGesture(audio: HTMLAudioElement, onSettled: () => void): void {
  const events = ['pointerdown', 'keydown'] as const
  const stop = () => {
    onSettled()
    events.forEach((name) => window.removeEventListener(name, onGesture, true))
  }
  const onGesture = (event: Event) => {
    stop()
    const target = event.target as Element | null
    if (target?.closest?.('[data-toggle-play]') || !audio.paused) {
      return
    }
    audio.play().catch(() => undefined)
  }
  events.forEach((name) => window.addEventListener(name, onGesture, true))
}

function applyMediaMetadata(track: Track | null): void {
  if (!('mediaSession' in navigator) || !track) {
    return
  }
  const cover = trackCover(track)
  const artworkUrl = cover ? new URL(cover, location.origin).href : null
  navigator.mediaSession.metadata = new MediaMetadata({
    title: track.title,
    artist: track.artist,
    album: track.album ?? '',
    artwork: artworkUrl
      ? [
          { src: artworkUrl, sizes: '512x512' },
          { src: artworkUrl, sizes: '256x256' },
        ]
      : [],
  })
}

function applyPositionState(audio: HTMLAudioElement, fallbackDuration: number): void {
  if (!('mediaSession' in navigator) || !('setPositionState' in navigator.mediaSession)) {
    return
  }
  const duration = isFinite(audio.duration) && audio.duration > 0 ? audio.duration : fallbackDuration
  if (!(duration > 0)) {
    return
  }
  try {
    navigator.mediaSession.setPositionState({
      duration,
      playbackRate: audio.playbackRate || 1,
      position: Math.min(Math.max(0, audio.currentTime), duration),
    })
  } catch {
    navigator.mediaSession.setPositionState()
  }
}

export function PlayerProvider({ children }: { children: ReactNode }) {
  const persisted = useMemo(() => loadPersisted(), [])
  const initialResume = useMemo(() => loadResume(), [])
  const audioRef = useRef<HTMLAudioElement>(new Audio())
  const loadedTrackRef = useRef<string | null>(null)
  const unshuffledRef = useRef<Track[] | null>(null)

  const [queue, setQueue] = useState<Track[]>(persisted.queue ?? [])
  const [index, setIndex] = useState(persisted.index ?? 0)
  const [playing, setPlaying] = useState(false)
  const [shuffle, setShuffle] = useState(persisted.shuffle ?? false)
  const [repeat, setRepeat] = useState<RepeatMode>(persisted.repeat ?? 'off')
  const [volume, setVolumeState] = useState(persisted.volume ?? 1)
  const [quality, setQualityState] = useState<Quality>(persisted.quality ?? 'original')
  const [sleepMinutes, setSleepMinutes] = useState<number | null>(null)
  const [sleepRemaining, setSleepRemaining] = useState(0)
  const sleepEndsAtRef = useRef<number | null>(null)
  const sleepFadeRef = useRef(1)
  const volumeRef = useRef(volume)
  const [time, setTime] = useState<PlayerTime>({ position: 0, duration: 0 })
  const [radioLoading, setRadioLoading] = useState(false)
  const [radioError, setRadioError] = useState<string | null>(null)
  const autoplayRef = useRef(initialResume?.playing ?? false)
  const resumeRef = useRef<Resume | null>(initialResume)
  const restoringRef = useRef(false)
  const awaitingGestureRef = useRef(false)
  const lastSaveRef = useRef(0)
  const fallbackDurationRef = useRef(0)
  const currentKeyRef = useRef<string | null>(null)
  const currentTrackRef = useRef<Track | null>(null)

  const current = queue[index] ?? null
  fallbackDurationRef.current = current?.duration ?? 0
  currentKeyRef.current = trackKey(current)
  currentTrackRef.current = current

  useEffect(() => {
    const data: Persisted = { queue, index, volume, quality, repeat, shuffle }
    localStorage.setItem(STORAGE_KEY, JSON.stringify(data))
  }, [queue, index, volume, quality, repeat, shuffle])

  const saveResume = useCallback(() => {
    const key = currentKeyRef.current
    const audio = audioRef.current
    if (!key || restoringRef.current) {
      return
    }
    lastSaveRef.current = Date.now()
    const resume: Resume = { key, position: audio.currentTime, playing: awaitingGestureRef.current || !audio.paused }
    localStorage.setItem(RESUME_KEY, JSON.stringify(resume))
  }, [])

  useEffect(() => {
    volumeRef.current = volume
    audioRef.current.volume = volume * sleepFadeRef.current
  }, [volume])

  useEffect(() => {
    if (sleepMinutes === null) {
      return
    }
    const audio = audioRef.current
    const tick = () => {
      const endsAt = sleepEndsAtRef.current
      if (endsAt === null) {
        return
      }
      const remaining = Math.max(0, Math.round((endsAt - Date.now()) / 1000))
      setSleepRemaining(remaining)
      if (remaining <= SLEEP_FADE_SECONDS) {
        sleepFadeRef.current = remaining / SLEEP_FADE_SECONDS
        audio.volume = volumeRef.current * sleepFadeRef.current
      }
      if (remaining === 0) {
        audio.pause()
        sleepEndsAtRef.current = null
        sleepFadeRef.current = 1
        audio.volume = volumeRef.current
        setSleepMinutes(null)
        setSleepRemaining(0)
      }
    }
    tick()
    const interval = window.setInterval(tick, 1000)
    return () => window.clearInterval(interval)
  }, [sleepMinutes])

  const setSleepTimer = useCallback((minutes: number | null) => {
    const audio = audioRef.current
    if (minutes === null || minutes <= 0) {
      sleepEndsAtRef.current = null
      sleepFadeRef.current = 1
      audio.volume = volumeRef.current
      setSleepMinutes(null)
      setSleepRemaining(0)
      return
    }
    sleepEndsAtRef.current = Date.now() + minutes * 60_000
    sleepFadeRef.current = 1
    audio.volume = volumeRef.current
    setSleepMinutes(minutes)
    setSleepRemaining(minutes * 60)
  }, [])

  useEffect(() => {
    const audio = audioRef.current
    const onPlay = () => connectAnalyser(audio)
    audio.addEventListener('play', onPlay)
    return () => {
      audio.removeEventListener('play', onPlay)
    }
  }, [])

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
    const resume = resumeRef.current
    resumeRef.current = null
    const position = resume && resume.key === trackKey(current) ? resume.position : 0
    setTime({ position, duration: current.duration ?? 0 })
    restoringRef.current = position > 0
    if (position > 0) {
      audio.addEventListener(
        'loadedmetadata',
        () => {
          if (loadedTrackRef.current === source) {
            audio.currentTime = position
            restoringRef.current = false
          }
        },
        { once: true },
      )
    }
    if (autoplayRef.current) {
      audio.play().catch((error: Error) => {
        setPlaying(false)
        if (error.name === 'NotAllowedError' && !awaitingGestureRef.current) {
          awaitingGestureRef.current = true
          resumeOnGesture(audio, () => {
            awaitingGestureRef.current = false
          })
        }
      })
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
    const onPlay = () => {
      setPlaying(true)
      saveResume()
    }
    const onPlaying = () => {
      applyMediaMetadata(currentTrackRef.current)
      applyPositionState(audio, fallbackDurationRef.current)
      if ('mediaSession' in navigator) {
        navigator.mediaSession.playbackState = 'playing'
      }
    }
    const onPositionChange = () => {
      applyPositionState(audio, fallbackDurationRef.current)
    }
    const onPause = () => {
      setPlaying(false)
      saveResume()
    }
    const onProgress = () => {
      if (Date.now() - lastSaveRef.current > RESUME_SAVE_INTERVAL) {
        saveResume()
      }
    }
    const onEnded = () => advanceRef.current(1, true)
    const onError = () => {
      setPlaying(false)
      window.setTimeout(() => advanceRef.current(1, true), 1500)
    }
    audio.addEventListener('timeupdate', onTime)
    audio.addEventListener('timeupdate', onProgress)
    audio.addEventListener('seeked', saveResume)
    audio.addEventListener('seeked', onPositionChange)
    audio.addEventListener('durationchange', onPositionChange)
    audio.addEventListener('playing', onPlaying)
    window.addEventListener('pagehide', saveResume)
    audio.addEventListener('durationchange', onTime)
    audio.addEventListener('play', onPlay)
    audio.addEventListener('pause', onPause)
    audio.addEventListener('ended', onEnded)
    audio.addEventListener('error', onError)
    return () => {
      audio.removeEventListener('timeupdate', onTime)
      audio.removeEventListener('timeupdate', onProgress)
      audio.removeEventListener('seeked', saveResume)
      audio.removeEventListener('seeked', onPositionChange)
      audio.removeEventListener('durationchange', onPositionChange)
      audio.removeEventListener('playing', onPlaying)
      window.removeEventListener('pagehide', saveResume)
      audio.removeEventListener('durationchange', onTime)
      audio.removeEventListener('play', onPlay)
      audio.removeEventListener('pause', onPause)
      audio.removeEventListener('ended', onEnded)
      audio.removeEventListener('error', onError)
    }
  }, [saveResume])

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

  const moveAt = useCallback(
    (from: number, to: number) => {
      if (from === to || from < 0 || from >= queue.length) {
        return
      }
      const bounded = Math.min(Math.max(to, 0), queue.length - 1)
      setQueue((items) => {
        if (from < 0 || from >= items.length) {
          return items
        }
        const next = [...items]
        const [track] = next.splice(from, 1)
        next.splice(bounded, 0, track)
        return next
      })
      setIndex((i) => {
        if (from === i) {
          return bounded
        }
        if (from < i && i <= bounded) {
          return i - 1
        }
        if (bounded < i && i <= from) {
          return i + 1
        }
        return i
      })
    },
    [queue.length],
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
          throw new Error(t('YouTube Music ничего не предложил'))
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
    const key = currentKeyRef.current
    autoplayRef.current = !audioRef.current.paused
    if (key) {
      resumeRef.current = { key, position: audioRef.current.currentTime, playing: autoplayRef.current }
    }
    setQualityState(nextQuality)
  }, [])

  useEffect(() => {
    if (!('mediaSession' in navigator) || !current) {
      return
    }
    applyMediaMetadata(current)
    navigator.mediaSession.setActionHandler('play', toggle)
    navigator.mediaSession.setActionHandler('pause', toggle)
    navigator.mediaSession.setActionHandler('nexttrack', next)
    navigator.mediaSession.setActionHandler('previoustrack', prev)
    navigator.mediaSession.setActionHandler('stop', () => audioRef.current.pause())
    navigator.mediaSession.setActionHandler('seekto', (details) => {
      if (details.seekTime !== undefined) {
        seek(details.seekTime)
      }
    })
  }, [current, toggle, next, prev, seek])

  useEffect(() => {
    if (playing && current && !isYoutube(current) && current.album_id) {
      recordAlbum(current.album_id)
    }
  }, [playing, current])

  useEffect(() => {
    if ('mediaSession' in navigator) {
      navigator.mediaSession.playbackState = playing ? 'playing' : 'paused'
    }
  }, [playing])

  const state = useMemo<PlayerState>(
    () => ({
      queue, index, current, playing, shuffle, repeat, volume, quality,
      sleepMinutes, sleepRemaining, setSleepTimer,
      playTracks, playAt, playNext, addToQueue, removeAt, moveAt, toggle, next, prev, seek, setVolume,
      toggleShuffle, cycleRepeat, setQuality, radioLoading, radioError, startRadio,
    }),
    [
      queue, index, current, playing, shuffle, repeat, volume, quality,
      sleepMinutes, sleepRemaining, setSleepTimer,
      playTracks, playAt, playNext, addToQueue, removeAt, moveAt, toggle, next, prev, seek, setVolume,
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
