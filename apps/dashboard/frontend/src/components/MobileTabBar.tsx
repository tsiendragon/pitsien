import { useCallback, useEffect, useRef, useState, type ReactNode } from 'react'

/**
 * Mobile bottom tab bar.
 *
 * Phones have no sidebar, so the bar used to shrink every nav item into one row — unreadable at
 * 320px. It now keeps a handful of core destinations and folds the rest into a "更多" sheet.
 * Nothing is removed: every route the desktop sidebar offers is still reachable from the sheet.
 * Desktop navigation lives in App's <aside> and is untouched by this component.
 */

export interface MobileNavItem {
  path: string
  id: string
  label: string
  icon: ReactNode
  group?: string
}

/** Core destinations, in display order. Ids match the nav registry in App.tsx. */
const PRIMARY_TAB_IDS = ['chat', 'live-sessions', 'tasks', 'settings'] as const

/** Split the nav registry into the few bar tabs and the rest, which go into "更多". */
export function splitMobileNav<T extends { id: string }>(items: readonly T[]): { primary: T[]; overflow: T[] } {
  const primary: T[] = []
  for (const id of PRIMARY_TAB_IDS) {
    const item = items.find(i => i.id === id)
    if (item) primary.push(item)
  }
  const primaryIds = new Set(primary.map(i => i.id))
  return { primary, overflow: items.filter(i => !primaryIds.has(i.id)) }
}

interface MobileTabBarProps {
  items: readonly MobileNavItem[]
  /** Route test supplied by App so tab and sheet selection match the desktop sidebar. */
  isActive: (path: string) => boolean
  onNavigate: (path: string) => void
  /** Rendered before the tabs (confirmation badge, supervisor button). */
  children?: ReactNode
  /** Hidden while the virtual keyboard is open or inside the native shells. */
  hidden?: boolean
}

function TabIcon({ icon }: { icon: ReactNode }) {
  return (
    <svg viewBox="0 0 24 24" className="w-5 h-5 stroke-current fill-none" strokeWidth={1.5} strokeLinecap="round" strokeLinejoin="round">
      {icon}
    </svg>
  )
}

export default function MobileTabBar({ items, isActive, onNavigate, children, hidden = false }: MobileTabBarProps) {
  const [moreOpen, setMoreOpen] = useState(false)
  const { primary, overflow } = splitMobileNav(items)
  const moreActive = overflow.some(i => isActive(i.path))

  const moreButtonRef = useRef<HTMLButtonElement>(null)
  const panelRef = useRef<HTMLDivElement>(null)
  const wasOpen = useRef(false)
  // Navigating away closes the sheet but leaves focus on the page, not on the "更多" button.
  const refocusMore = useRef(true)

  useEffect(() => {
    if (!moreOpen) return
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') setMoreOpen(false)
    }
    document.addEventListener('keydown', onKeyDown)
    return () => document.removeEventListener('keydown', onKeyDown)
  }, [moreOpen])

  // Move focus into the sheet on open, and back to its trigger on a real dismissal.
  useEffect(() => {
    if (moreOpen) panelRef.current?.focus()
    else if (wasOpen.current && refocusMore.current) moreButtonRef.current?.focus()
    wasOpen.current = moreOpen
    refocusMore.current = true
  }, [moreOpen])

  const go = useCallback((path: string) => {
    refocusMore.current = false
    setMoreOpen(false)
    onNavigate(path)
  }, [onNavigate])

  const groups = [...new Set(overflow.map(i => i.group || 'More'))]

  return (
    <>
      <nav
        aria-label="移动端导航"
        className={`md:hidden flex justify-around items-center bg-bg border-t border-border px-1 pt-2 pb-[max(0.5rem,env(safe-area-inset-bottom,0.5rem))] ${hidden ? 'hidden' : ''}`}
      >
        {children}
        {primary.map(item => {
          const active = isActive(item.path)
          return (
            <button
              key={item.id}
              type="button"
              aria-current={active ? 'page' : undefined}
              className={`flex flex-col items-center justify-center gap-0.5 flex-1 h-full min-h-[44px] bg-transparent border-none cursor-pointer transition-colors ${active ? 'text-accent' : 'text-muted'}`}
              onClick={() => go(item.path)}
            >
              <TabIcon icon={item.icon} />
              <span className="text-2xs font-medium">{item.label}</span>
            </button>
          )
        })}
        {overflow.length > 0 && (
          <button
            ref={moreButtonRef}
            type="button"
            aria-haspopup="dialog"
            aria-expanded={moreOpen}
            aria-current={moreActive ? 'page' : undefined}
            className={`flex flex-col items-center justify-center gap-0.5 flex-1 h-full min-h-[44px] bg-transparent border-none cursor-pointer transition-colors ${moreActive ? 'text-accent' : 'text-muted'}`}
            onClick={() => setMoreOpen(open => !open)}
          >
            <svg viewBox="0 0 24 24" className="w-5 h-5 stroke-current fill-none" strokeWidth={1.5} strokeLinecap="round" strokeLinejoin="round">
              <circle cx="5" cy="12" r="1.6" /><circle cx="12" cy="12" r="1.6" /><circle cx="19" cy="12" r="1.6" />
            </svg>
            <span className="text-2xs font-medium">更多</span>
          </button>
        )}
      </nav>

      {moreOpen && (
        <div
          className="md:hidden fixed inset-0 z-50 flex items-end justify-center bg-bg backdrop-blur-sm animate-rise"
          role="dialog"
          aria-modal="true"
          aria-label="更多导航"
          onClick={() => setMoreOpen(false)}
        >
          <div
            ref={panelRef}
            tabIndex={-1}
            className="w-full max-w-md bg-card border-t border-border rounded-t-xl shadow-xl max-h-[70dvh] overflow-y-auto outline-none px-3 pt-3 pb-[max(1rem,env(safe-area-inset-bottom,1rem))]"
            onClick={e => e.stopPropagation()}
          >
            <div className="flex items-center justify-between px-1 pb-2">
              <span className="text-sm font-bold text-text-strong">更多</span>
              <button
                type="button"
                className="text-muted text-body-s cursor-pointer hover:text-text bg-transparent border-none font-body min-h-[44px] px-2"
                onClick={() => setMoreOpen(false)}
                aria-label="关闭更多导航"
              >
                ✕
              </button>
            </div>
            {groups.map(group => (
              <div key={group} className="mb-2">
                <div className="px-2 py-1.5 text-2xs font-medium uppercase tracking-wider text-muted">{group}</div>
                <div className="grid gap-0.5">
                  {overflow.filter(i => (i.group || 'More') === group).map(item => {
                    const active = isActive(item.path)
                    return (
                      <button
                        key={item.id}
                        type="button"
                        aria-current={active ? 'page' : undefined}
                        className={`flex items-center gap-2.5 w-full min-h-[44px] px-2.5 rounded-md text-sm font-medium bg-transparent border-none cursor-pointer text-left transition duration-200 ease-in-out ${active ? 'text-text-strong bg-accent-subtle' : 'text-muted hover:text-text hover:bg-bg-hover'}`}
                        onClick={() => go(item.path)}
                      >
                        <span className={`w-4 h-4 flex items-center justify-center shrink-0 ${active ? 'opacity-100 text-accent' : 'opacity-70'}`}>
                          <TabIcon icon={item.icon} />
                        </span>
                        <span className="truncate">{item.label}</span>
                      </button>
                    )
                  })}
                </div>
              </div>
            ))}
          </div>
        </div>
      )}
    </>
  )
}