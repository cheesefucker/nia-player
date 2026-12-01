import { useEffect, useState } from 'react'
import type { CoverLines } from './coverVector'

export type { CoverLines, Rgb } from './coverVector'
export { cluster, displayColor, distance, nearest } from './coverVector'

const DB_NAME = 'ponos-cover-lines'
const STORE = 'lines'
const VERSION = 1
const WORKERS = Math.max(1, Math.min(3, (navigator.hardwareConcurrency || 2) - 1))

const cache = new Map<string, CoverLines | null>()
const pending = new Map<string, Promise<CoverLines | null>>()
const callbacks = new Map<number, (lines: CoverLines | null) => void>()
const workers: Worker[] = []
let nextJob = 0
let database: Promise<IDBDatabase | null> | null = null

function openDatabase(): Promise<IDBDatabase | null> {
  if (!database) {
    database = new Promise((resolve) => {
      try {
        const request = indexedDB.open(DB_NAME, VERSION)
        request.onupgradeneeded = () => {
          request.result.createObjectStore(STORE)
        }
        request.onsuccess = () => resolve(request.result)
        request.onerror = () => resolve(null)
      } catch {
        resolve(null)
      }
    })
  }
  return database
}

async function readStored(url: string): Promise<CoverLines | null | undefined> {
  const db = await openDatabase()
  if (!db) {
    return undefined
  }
  return new Promise((resolve) => {
    const request = db.transaction(STORE, 'readonly').objectStore(STORE).get(url)
    request.onsuccess = () => resolve(request.result as CoverLines | null | undefined)
    request.onerror = () => resolve(undefined)
  })
}

async function store(url: string, lines: CoverLines | null): Promise<void> {
  const db = await openDatabase()
  if (db) {
    db.transaction(STORE, 'readwrite').objectStore(STORE).put(lines, url)
  }
}

function worker(job: number): Worker {
  const index = job % WORKERS
  if (!workers[index]) {
    const created = new Worker(new URL('./coverWorker.ts', import.meta.url), { type: 'module' })
    created.onmessage = (event: MessageEvent<{ id: number; lines: CoverLines | null }>) => {
      callbacks.get(event.data.id)?.(event.data.lines)
      callbacks.delete(event.data.id)
    }
    workers[index] = created
  }
  return workers[index]
}

function compute(url: string): Promise<CoverLines | null> {
  nextJob += 1
  const id = nextJob
  return new Promise((resolve) => {
    callbacks.set(id, resolve)
    worker(id).postMessage({ id, url: new URL(url, location.href).href })
  })
}

async function load(url: string): Promise<CoverLines | null> {
  const stored = await readStored(url)
  if (stored !== undefined) {
    return stored
  }
  const lines = await compute(url)
  store(url, lines)
  return lines
}

export function useCoverLines(url: string | null | undefined): CoverLines | null {
  const [, setReady] = useState<string | null>(null)

  useEffect(() => {
    if (!url || cache.has(url)) {
      return
    }
    let cancelled = false
    const job = pending.get(url) ?? load(url)
    pending.set(url, job)
    job.then((lines) => {
      cache.set(url, lines)
      pending.delete(url)
      if (!cancelled) {
        setReady(url)
      }
    })
    return () => {
      cancelled = true
    }
  }, [url])

  return url ? cache.get(url) ?? null : null
}
