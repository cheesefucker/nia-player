import { useEffect, useState } from 'react'

interface BeforeInstallPromptEvent extends Event {
  prompt: () => Promise<void>
  userChoice: Promise<{ outcome: 'accepted' | 'dismissed' }>
}

let deferred: BeforeInstallPromptEvent | null = null
const listeners = new Set<() => void>()

function notify() {
  listeners.forEach((listener) => listener())
}

window.addEventListener('beforeinstallprompt', (event) => {
  event.preventDefault()
  deferred = event as BeforeInstallPromptEvent
  notify()
})

window.addEventListener('appinstalled', () => {
  deferred = null
  notify()
})

export function isStandalone(): boolean {
  return window.matchMedia('(display-mode: standalone)').matches
}

export function useInstall(): { canInstall: boolean; standalone: boolean; install: () => Promise<boolean> } {
  const [, setTick] = useState(0)

  useEffect(() => {
    const listener = () => setTick((t) => t + 1)
    listeners.add(listener)
    return () => {
      listeners.delete(listener)
    }
  }, [])

  const install = async () => {
    if (!deferred) {
      return false
    }
    const prompt = deferred
    deferred = null
    await prompt.prompt()
    const choice = await prompt.userChoice
    notify()
    return choice.outcome === 'accepted'
  }

  return { canInstall: deferred !== null, standalone: isStandalone(), install }
}
