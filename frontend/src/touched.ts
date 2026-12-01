import type { MouseEvent } from 'react'

export function markTouched(event: MouseEvent<HTMLElement>): void {
  event.currentTarget.dataset.touched = '1'
}
