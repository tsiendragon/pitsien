import { Component, type ReactNode } from 'react'

interface Props {
  children: ReactNode
  sessionId?: string
  onBack: () => void
}

interface State {
  error: Error | null
}

/** Keep a broken Live transcript inside a recoverable page instead of blanking the app. */
export default class LiveSessionErrorBoundary extends Component<Props, State> {
  state: State = { error: null }

  static getDerivedStateFromError(error: Error): State {
    return { error }
  }

  componentDidCatch(error: Error, info: React.ErrorInfo) {
    console.error('[LiveSessionErrorBoundary] 会话渲染失败', error, info.componentStack)
  }

  componentDidUpdate(previous: Props) {
    if (this.state.error && previous.sessionId !== this.props.sessionId) {
      this.setState({ error: null })
    }
  }

  render() {
    if (!this.state.error) return this.props.children

    return (
      <main className="flex min-h-0 flex-1 flex-col bg-bg">
        <header className="flex h-8 shrink-0 items-center border-b border-border bg-card px-3 text-2xs text-muted">
          Live Pi 会话
        </header>
        <div className="flex flex-1 items-center justify-center p-6">
          <div role="alert" className="w-full max-w-lg rounded-xl border border-danger bg-card p-6 text-center shadow-lg">
            <h1 className="text-lg font-semibold text-text-strong">会话内容渲染失败</h1>
            <p className="mt-2 text-sm text-muted">可以重试当前会话，或返回会话列表。会话数据不会因这次渲染异常被清除。</p>
            <pre aria-label="错误摘要" className="mt-4 max-h-40 overflow-auto whitespace-pre-wrap break-words rounded-lg border border-border bg-bg p-3 text-left font-mono text-xs text-danger">
              {this.state.error.message || '未知渲染错误'}
            </pre>
            <div className="mt-4 flex flex-wrap justify-center gap-2">
              <button type="button" onClick={() => this.setState({ error: null })} className="rounded-lg border-none bg-accent px-4 py-2 text-sm font-medium text-accent-fg hover:bg-accent-hover">
                重试当前会话
              </button>
              <button type="button" onClick={this.props.onBack} className="rounded-lg border border-border bg-bg px-4 py-2 text-sm text-muted hover:border-accent hover:text-text">
                返回会话列表
              </button>
            </div>
          </div>
        </div>
      </main>
    )
  }
}
