import { useLayoutEffect, useRef, useState, type MutableRefObject, type RefObject } from 'react'
import { flushSync } from 'react-dom'
import { useAppDispatch } from '../../store'
import { earlierEntriesLoaded, type LiveSessionDetailState } from '../../store/liveSessionsSlice'
import { liveSessionApi } from './api'

export function useEarlierEntries(detail: LiveSessionDetailState | undefined, scroll: RefObject<HTMLDivElement>, atBottom: MutableRefObject<boolean>) {
  const dispatch = useAppDispatch()
  const processInstanceId = detail?.summary.processInstanceId
  const page = detail?.earlierPage
  const before = page?.nextBefore === undefined ? detail?.snapshotStartIndex : page.nextBefore
  const available = !!detail?.entriesTruncated && before != null && before > 0
  const [status, setStatus] = useState<'idle' | 'loading' | 'error'>('idle')
  const pending = useRef<object | null>(null)
  const restoredTop = useRef<number | null>(null)

  // A new snapshot replaces the raw cursor, even when its numeric value repeats.
  useLayoutEffect(() => {
    setStatus('idle')
    restoredTop.current = null
    return () => { pending.current = null }
  }, [processInstanceId, page])

  async function load() {
    const el = scroll.current
    if (!el || !available || !processInstanceId || pending.current) return
    const request = {}
    pending.current = request
    atBottom.current = false
    setStatus('loading')
    try {
      const result = await liveSessionApi.entries(processInstanceId, before)
      if (pending.current !== request) return
      // Measure at commit time: the reader may have scrolled during the request.
      const { scrollHeight, scrollTop } = el
      atBottom.current = false
      flushSync(() => dispatch(earlierEntriesLoaded({ processInstanceId, ...result })))
      el.scrollTop = el.scrollHeight - scrollHeight + scrollTop
      restoredTop.current = el.scrollTop
    } catch {
      if (pending.current === request) setStatus('error')
    } finally {
      if (pending.current === request) pending.current = null
    }
  }

  function handleScroll() {
    const el = scroll.current
    if (!el || el.scrollTop === restoredTop.current) return // Our own scroll event is not a request to resume following.
    restoredTop.current = null
    atBottom.current = el.scrollHeight - el.scrollTop - el.clientHeight < 40
    if (el.scrollTop < 60 && status === 'idle') void load()
  }

  return { available, status, load, handleScroll }
}
