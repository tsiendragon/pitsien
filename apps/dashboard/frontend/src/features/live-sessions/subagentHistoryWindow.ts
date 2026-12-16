export type SubagentHistoryWindow = '1h' | '6h' | '24h' | '7d' | 'all'

export const SUBAGENT_HISTORY_WINDOW_EVENT = 'mc-subagent-history-window'
const LS_KEY = 'mc-subagent-history-window'
const VALUES: readonly SubagentHistoryWindow[] = ['1h', '6h', '24h', '7d', 'all']

/** Read the display-only subagent history window; unknown stored values use the default. */
export function loadSubagentHistoryWindow(): SubagentHistoryWindow {
  const stored = localStorage.getItem(LS_KEY)
  return VALUES.includes(stored as SubagentHistoryWindow) ? stored as SubagentHistoryWindow : '1h'
}

/** Persist the window and notify open views without reloading the page. */
export function saveSubagentHistoryWindow(value: SubagentHistoryWindow) {
  localStorage.setItem(LS_KEY, value)
  window.dispatchEvent(new CustomEvent(SUBAGENT_HISTORY_WINDOW_EVENT))
}
