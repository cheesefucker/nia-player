import { vectorizeImage } from './coverVector'

self.onmessage = async (event: MessageEvent<{ id: number; url: string }>) => {
  const { id, url } = event.data
  try {
    const response = await fetch(url)
    if (!response.ok) {
      self.postMessage({ id, lines: null })
      return
    }
    const bitmap = await createImageBitmap(await response.blob())
    const lines = vectorizeImage(bitmap)
    bitmap.close()
    self.postMessage({ id, lines })
  } catch {
    self.postMessage({ id, lines: null })
  }
}
