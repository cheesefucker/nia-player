import { useSyncExternalStore } from 'react'

const STORAGE_KEY = 'ponos.stylizedCovers'
const listeners = new Set<() => void>()

function read(): boolean {
  return localStorage.getItem(STORAGE_KEY) !== '0'
}

let stylized = read()

function subscribe(listener: () => void): () => void {
  listeners.add(listener)
  return () => {
    listeners.delete(listener)
  }
}

export function setStylizedCovers(enabled: boolean): void {
  stylized = enabled
  localStorage.setItem(STORAGE_KEY, enabled ? '1' : '0')
  listeners.forEach((listener) => listener())
}

export function useStylizedCovers(): boolean {
  return useSyncExternalStore(subscribe, () => stylized)
}
