import { useEffect, useRef, useState } from 'react'
import type { PointerEvent as ReactPointerEvent } from 'react'
import { formatDuration, isYoutube, trackCover } from '../api'
import { usePlayer } from '../player/PlayerContext'
import { Cover } from './Cover'
import { Icon } from './Icon'
import { TrackMeta } from './TrackMeta'
import { t } from '../i18n'

const DRAG_THRESHOLD = 6
const EDGE_ZONE = 48
const EDGE_SPEED = 12

interface DragState {
  from: number
  pointerId: number
  offsetY: number
  startRowTop: number
  startScrollTop: number
  delta: number
  target: number
}

export function QueuePanel({ onClose, closing = false }: { onClose: () => void; closing?: boolean }) {
  const { queue, index, shuffle, playAt, removeAt, moveAt } = usePlayer()
  const listRef = useRef<HTMLDivElement>(null)
  const itemRefs = useRef<(HTMLDivElement | null)[]>([])
  const dragRef = useRef<DragState | null>(null)
  const pendingRef = useRef<{ from: number; pointerId: number; startX: number; startY: number } | null>(null)
  const pointerRef = useRef(0)
  const movedRef = useRef(false)
  const [drag, setDrag] = useState<DragState | null>(null)

  const canDrag = !shuffle

  function updateDrag(next: DragState | null): void {
    dragRef.current = next
    setDrag(next)
  }

  function computeDelta(clientY: number, state: DragState): number {
    const list = listRef.current
    if (!list) {
      return 0
    }
    return clientY - state.offsetY - state.startRowTop + (list.scrollTop - state.startScrollTop)
  }

  function computeTarget(clientY: number, from: number): number {
    let gap = 0
    for (let i = 0; i < itemRefs.current.length; i++) {
      const item = itemRefs.current[i]
      if (!item || i === from) {
        continue
      }
      const rect = item.getBoundingClientRect()
      if (clientY > rect.top + rect.height / 2) {
        gap += 1
      }
    }
    return gap
  }

  function beginDrag(from: number, pointerId: number, clientY: number): void {
    const list = listRef.current
    const item = itemRefs.current[from]
    if (!list || !item) {
      return
    }
    const rowRect = item.getBoundingClientRect()
    const state: DragState = {
      from,
      pointerId,
      offsetY: clientY - rowRect.top,
      startRowTop: rowRect.top,
      startScrollTop: list.scrollTop,
      delta: 0,
      target: from,
    }
    updateDrag(state)
    movedRef.current = true
  }

  function finishDrag(): void {
    const state = dragRef.current
    pendingRef.current = null
    updateDrag(null)
    if (state && state.target !== state.from) {
      moveAt(state.from, state.target)
    }
  }

  function cancelDrag(): void {
    pendingRef.current = null
    updateDrag(null)
  }

  useEffect(() => {
    let rafId = 0

    const onMove = (event: PointerEvent) => {
      pointerRef.current = event.clientY
      const pending = pendingRef.current
      if (pending && !dragRef.current && event.pointerId === pending.pointerId) {
        const dx = Math.abs(event.clientX - pending.startX)
        const dy = Math.abs(event.clientY - pending.startY)
        if (dx > DRAG_THRESHOLD || dy > DRAG_THRESHOLD) {
          beginDrag(pending.from, pending.pointerId, event.clientY)
        }
        return
      }
      const state = dragRef.current
      if (!state || event.pointerId !== state.pointerId) {
        return
      }
      event.preventDefault()
      const next: DragState = {
        ...state,
        delta: computeDelta(event.clientY, state),
        target: computeTarget(event.clientY, state.from),
      }
      updateDrag(next)
    }

    const onUp = (event: PointerEvent) => {
      const state = dragRef.current
      if (state && event.pointerId === state.pointerId) {
        finishDrag()
      }
      if (pendingRef.current && event.pointerId === pendingRef.current.pointerId) {
        pendingRef.current = null
      }
    }

    const onCancel = (event: PointerEvent) => {
      if (dragRef.current && event.pointerId === dragRef.current.pointerId) {
        cancelDrag()
      }
      if (pendingRef.current && event.pointerId === pendingRef.current.pointerId) {
        pendingRef.current = null
      }
    }

    const tick = () => {
      rafId = requestAnimationFrame(tick)
      const state = dragRef.current
      const list = listRef.current
      if (!state || !list) {
        return
      }
      const rect = list.getBoundingClientRect()
      const y = pointerRef.current
      if (y < rect.top + EDGE_ZONE) {
        list.scrollTop -= EDGE_SPEED
      } else if (y > rect.bottom - EDGE_ZONE) {
        list.scrollTop += EDGE_SPEED
      } else {
        return
      }
      updateDrag({
        ...state,
        delta: computeDelta(y, state),
        target: computeTarget(y, state.from),
      })
    }

    window.addEventListener('pointermove', onMove, { passive: false })
    window.addEventListener('pointerup', onUp)
    window.addEventListener('pointercancel', onCancel)
    return () => {
      cancelAnimationFrame(rafId)
      window.removeEventListener('pointermove', onMove)
      window.removeEventListener('pointerup', onUp)
      window.removeEventListener('pointercancel', onCancel)
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  function onRowPointerDown(event: ReactPointerEvent, i: number): void {
    movedRef.current = false
    if (event.pointerType === 'mouse' && event.button !== 0) {
      return
    }
    if (!canDrag) {
      return
    }
    if (event.pointerType !== 'mouse' && !(event.target as Element).closest('.queue-item__grip')) {
      return
    }
    if (event.pointerType === 'mouse' && !(event.target as Element).closest('button')) {
      event.preventDefault()
    }
    pendingRef.current = { from: i, pointerId: event.pointerId, startX: event.clientX, startY: event.clientY }
  }

  function onRowClick(i: number): void {
    if (movedRef.current) {
      movedRef.current = false
      return
    }
    playAt(i)
  }

  const dropLine = drag && drag.target !== drag.from ? (drag.target > drag.from ? drag.target + 1 : drag.target) : null

  return (
    <aside className={`queue-panel ${closing ? 'is-closing' : ''}`}>
      <div className="queue-panel__header">
        <h3>{t('Очередь')} · {queue.length}</h3>
        <button className="icon-button" onClick={onClose} aria-label={t('Закрыть')}>
          <Icon name="close" />
        </button>
      </div>
      <div className="queue-panel__now">
        <TrackMeta />
      </div>
      <div
        ref={listRef}
        className={`queue-panel__list ${drag ? 'queue-panel__list--dragging' : ''}`}
      >
        {queue.map((track, i) => {
          const isDragging = drag?.from === i
          return (
            <div
              key={`${track.id}-${i}`}
              ref={(el) => {
                itemRefs.current[i] = el
              }}
              className={`queue-item ${i === index ? 'queue-item--active' : ''} ${i < index ? 'queue-item--past' : ''} ${isDragging ? 'queue-item--dragging' : ''} ${dropLine === i ? 'queue-item--drop' : ''}`}
              style={isDragging && drag ? { transform: `translateY(${drag.delta}px)` } : undefined}
              onPointerDown={(e) => onRowPointerDown(e, i)}
              onDragStart={(e) => e.preventDefault()}
              onClick={() => onRowClick(i)}
            >
              <span
                className={`queue-item__grip ${canDrag ? '' : 'queue-item__grip--hidden'}`}
                aria-hidden="true"
              >
                <Icon name="grip" size={16} />
              </span>
              <Cover src={trackCover(track)} title={track.album || track.title} className="queue-item__cover" />
              <div className="queue-item__meta">
                <div className="queue-item__title">{track.title}</div>
                <div className="queue-item__artist">
                  {isYoutube(track) && <span className="yt-badge">YT</span>}
                  {track.artist}
                </div>
              </div>
              <span className="queue-item__time">{formatDuration(track.duration)}</span>
              {i !== index && (
                <button
                  className="icon-button"
                  onClick={(e) => {
                    e.stopPropagation()
                    removeAt(i)
                  }}
                  aria-label={t('Убрать')}
                >
                  <Icon name="close" size={16} />
                </button>
              )}
            </div>
          )
        })}
        {dropLine !== null && dropLine >= queue.length && (
          <div className="queue-item queue-item--drop-end" />
        )}
      </div>
    </aside>
  )
}