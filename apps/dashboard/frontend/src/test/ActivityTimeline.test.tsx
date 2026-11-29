import { fireEvent, render, screen, within } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import ActivityTimeline from '../features/live-sessions/ActivityTimeline'

describe('ActivityTimeline', () => {
  it('shows quote/comment follow-ups inside the activity that owns them', () => {
    render(<ActivityTimeline activities={[
      {
        id: 'activity-1',
        title: '核对近期订单',
        sourceLabel: '用户请求',
        status: 'done',
        steps: [{ id: 'read', label: '读取订单记录', status: 'done', entryIndex: 2 }],
        replies: [],
        followUps: [
          { id: 'follow-up-3', kind: 'quote', text: '引用（来自 Agent 回复）：\n> 订单金额和时间都对得上\n\n那渠道为什么缺？', entryIndex: 3 },
          { id: 'follow-up-5', kind: 'comment', text: 'Please review and address the comment in docs/plan.md:', entryIndex: 5, queued: true },
          {
            id: 'follow-up-7',
            kind: 'comment',
            entryIndex: 7,
            text: ['Please review and address these comments about the quoted parts of our conversation:', '', '[1] Agent 回复', 'Quoted: "订单金额和时间都对得上"', 'Comment: 这条结论要补上渠道字段的依据', '', '[2] Agent 回复', 'Quoted: "风险入口已检查"', 'Comment: 说明检查了哪些入口'].join('\n'),
          },
        ],
      },
    ]} />)

    const card = screen.getByRole('article')
    expect(within(card).getByText(/引用 \/ 批注追问 · 3 条/)).toBeInTheDocument()
    expect(within(card).getByText(/并入本活动，不另开一个/)).toBeInTheDocument()
    expect(within(card).getByText('引用回复')).toBeInTheDocument()
    expect(within(card).getAllByText('批注')).toHaveLength(2)
    // 排队中的追问明确标出来，且不进入「排队中的输入」那一行。
    expect(within(card).getByText('排队中，等 Pi 接手')).toBeInTheDocument()
    expect(within(card).queryByText(/排队中的输入/)).toBeNull()
    // 长追问（多轮批注）可以展开看全文，默认只露前三行。
    const longBody = within(card).getByText(/\[2\] Agent 回复/)
    expect(longBody.className).toContain('line-clamp-3')
    fireEvent.click(within(card).getAllByRole('button', { name: '展开批注追问全文' })[0])
    expect(longBody.className).not.toContain('line-clamp-3')
  })

  it('interleaves follow-ups and replies by when they actually happened', () => {
    render(<ActivityTimeline activities={[{
      id: 'activity-1',
      title: '补齐三个模型的状态',
      sourceLabel: '用户请求',
      status: 'done',
      steps: [],
      replies: [
        { id: 'reply-1', text: '模型文件都齐了，但服务还没真跑通。', kind: 'final', entryIndex: 4, related: [] },
        { id: 'reply-2', text: '服务已起，冒烟测试通过。', kind: 'final', entryIndex: 12, related: [] },
      ],
      followUps: [
        { id: 'follow-up-8', kind: 'quote', text: '引用（来自 Agent 回复）：\n> 模型文件都齐了\n\n那先把服务起来验证？', entryIndex: 8 },
        { id: 'follow-up-20', kind: 'comment', text: 'Please review and address the comment in docs/plan.md:', entryIndex: 20 },
      ],
    }]} />)

    const activity = screen.getByRole('article')
    // 两种内容合成一条时间线：标题只报总数，不再各自分段。
    expect(within(activity).getByText('Agent 回复 · 2 条')).toBeInTheDocument()
    expect(within(activity).getByText(/引用 \/ 批注追问 · 2 条（并入本活动，不另开一个）/)).toBeInTheDocument()
    const text = activity.textContent ?? ''
    const order = ['模型文件都齐了', '那先把服务起来验证？', '服务已起，冒烟测试通过。', 'docs/plan.md'].map(needle => text.indexOf(needle))
    expect(order.every(position => position >= 0)).toBe(true)
    expect(order).toEqual([...order].sort((left, right) => left - right))
  })

  it('renders activities in chronological order with explicit step completion states', () => {
    render(<ActivityTimeline activities={[
      {
        id: 'activity-1',
        title: '核对近期出金订单',
        sourceLabel: 'Agent 阶段报告',
        startedAt: '2026-10-08 10:42:05',
        status: 'done',
        plan: {
          lines: [{
            text: '先核对订单金额、时间与渠道，再确认是否需要升级。',
            entryIndex: 1,
            related: ['检查订单数据：orders.csv'],
          }],
          items: [{ id: 'plan-1', label: '核对订单', status: 'done', entryIndex: 1 }],
        },
        replies: [],
        steps: [
          { id: 'read', label: '检查订单数据', detail: 'orders.csv', status: 'done', entryIndex: 2 },
          { id: 'query', label: '核对交易通道', detail: 'Web · 3 条记录', status: 'done', entryIndex: 4 },
        ],
      },
      {
        id: 'activity-2',
        title: '检查风险请求入口',
        sourceLabel: 'Agent 进度说明',
        startedAt: '2026-10-08 10:55:26',
        status: 'running',
        plan: { lines: [], items: [] },
        replies: [{
          id: 'reply-2-1',
          text: '先在风险入口里定位这段代码。',
          kind: 'commentary',
          entryIndex: 6,
          related: ['定位入口代码：risk_router.py', '运行回归测试：vitest'],
        }],
        steps: [
          { id: 'search', label: '定位入口代码', detail: 'risk_router.py', status: 'done', entryIndex: 7 },
          { id: 'test', label: '运行回归测试', detail: 'vitest', status: 'running', entryIndex: 9 },
          { id: 'verify', label: '核实结果', status: 'pending', entryIndex: 11 },
          { id: 'compare', label: '对照订单与风险记录', status: 'pending', entryIndex: 12 },
          { id: 'report', label: '整理最终报告', status: 'pending', entryIndex: 13 },
          { id: 'update', label: '更新分析结论', status: 'pending', entryIndex: 14 },
        ],
      },
    ]} />)

    const activities = screen.getAllByRole('article')
    expect(activities).toHaveLength(2)
    expect(within(activities[0]!).getByText('#1')).toBeTruthy()
    expect(within(activities[0]!).getByText('核对近期出金订单')).toBeTruthy()
    // 已完成的步骤只用对勾图标表示，文字只留在活动徽标上
    expect(within(activities[0]!).getAllByText('已完成')).toHaveLength(1)
    expect(within(activities[0]!).getByText('检查订单数据')).toBeTruthy()
    expect(within(activities[0]!).getByText('Agent 计划')).toBeTruthy()
    expect(within(activities[0]!).getByText('先核对订单金额、时间与渠道，再确认是否需要升级。')).toBeTruthy()
    expect(within(activities[0]!).getByText('核对订单')).toBeTruthy()
    expect(within(activities[0]!).getByText('接着做了：检查订单数据：orders.csv')).toBeTruthy()
    expect(within(activities[1]!).queryByText('Agent 计划')).toBeNull()
    expect(within(activities[1]!).getByText('#2')).toBeTruthy()
    expect(within(activities[1]!).getByText('检查风险请求入口')).toBeTruthy()
    expect(within(activities[1]!).getAllByText('进行中')).toHaveLength(2)
    expect(within(activities[1]!).getAllByText('未完成')).toHaveLength(3)
    expect(within(activities[0]!).queryByText('Agent 回复')).toBeNull()
    expect(within(activities[1]!).getByText('Agent 回复')).toBeTruthy()
    expect(within(activities[1]!).getByText('进度说明')).toBeTruthy()
    expect(within(activities[1]!).getByText('先在风险入口里定位这段代码。')).toBeTruthy()
    expect(within(activities[1]!).getByText('接着做了：定位入口代码：risk_router.py、运行回归测试：vitest')).toBeTruthy()
    expect(within(activities[1]!).queryByText('更新分析结论')).toBeNull()
    fireEvent.click(within(activities[1]!).getByRole('button', { name: '展开其余 1 项' }))
    expect(within(activities[1]!).getByText('更新分析结论')).toBeTruthy()
    // 2 个已完成步骤 + 1 个已完成计划要点 + 活动 2 的 1 个已完成步骤
    expect(screen.getAllByLabelText('已完成')).toHaveLength(4)
  })

  it('renders the agent reply body and collapses a long one', () => {
    const longReply = Array.from({ length: 20 }, (_, index) => `第 ${index + 1} 行说明`).join('\n')
    render(<ActivityTimeline activities={[{
      id: 'activity-1',
      title: '核对近期出金订单',
      sourceLabel: '用户请求',
      startedAt: '2026-10-08 10:42:05',
      status: 'done',
      steps: [],
      replies: [
        { id: 'reply-1', text: '核对完成：3 笔订单全部匹配。', kind: 'final', entryIndex: 3, related: [] },
        { id: 'reply-2', text: longReply, kind: 'commentary', entryIndex: 5, related: [] },
      ],
    }]} />)

    const activity = screen.getByRole('article')
    expect(within(activity).getByText('Agent 回复 · 2 条')).toBeTruthy()
    expect(within(activity).getByText('回复正文')).toBeTruthy()
    expect(within(activity).getByText('核对完成：3 笔订单全部匹配。')).toBeTruthy()
    expect(within(activity).queryByText(/第 20 行说明/)).toBeNull()
    fireEvent.click(within(activity).getByRole('button', { name: '展开全部正文（20 行）' }))
    expect(within(activity).getByText(/第 20 行说明/)).toBeTruthy()
    expect(within(activity).getByRole('button', { name: '收起正文' })).toBeTruthy()
  })

  it('marks agent text as quotable so replies can be quoted or commented', () => {
    render(<ActivityTimeline activities={[{
      id: 'activity-1',
      title: '这一步你为什么这么做？',
      sourceLabel: '用户请求',
      status: 'done',
      plan: {
        lines: [{ text: '先核对文档再改代码。', entryIndex: 1, related: [], entryId: 'entry-plan' }],
        items: [],
      },
      steps: [],
      replies: [{
        id: 'reply-1',
        text: '因为旧代码把两个概念混在一起了。',
        kind: 'final',
        entryIndex: 5,
        related: [],
        entryId: 'entry-reply',
      }],
    }]} />)

    const anchors = screen.getAllByRole('article')[0]!.querySelectorAll('[data-msg-anchor]')
    expect(anchors).toHaveLength(2)
    expect([...anchors].map(node => node.getAttribute('data-msg-role'))).toEqual(['assistant', 'assistant'])
    expect([...anchors].map(node => node.getAttribute('data-msg-id'))).toEqual(['entry-plan', 'entry-reply'])
    expect(within(anchors[0] as HTMLElement).getByText('先核对文档再改代码。')).toBeTruthy()
    expect(within(anchors[1] as HTMLElement).getByText('因为旧代码把两个概念混在一起了。')).toBeTruthy()
  })

  it('opens a step file in the dashboard and shows queued inputs', () => {
    const onFileOpen = vi.fn()
    render(<ActivityTimeline onFileOpen={onFileOpen} activities={[{
      id: 'activity-1',
      title: '没有问题吧 可以关闭流程了？',
      sourceLabel: '用户请求',
      status: 'running',
      steps: [{ id: 'read', label: '读取文件', detail: 'process.md', path: '/repo/docs/process.md', status: 'done', entryIndex: 3 }],
      replies: [],
      queuedInputs: ['另外在操作步骤可以把文件放在一起吗'],
    }]} />)

    const activity = screen.getByRole('article')
    // 文件名跟在操作后面（同一个步骤行），不再另起一列。
    const row = screen.getByText('读取文件').closest('li') as HTMLElement
    expect(within(row).getByText('process.md')).toBeTruthy()
    fireEvent.click(within(row).getByRole('button', { name: /process\.md/ }))
    expect(onFileOpen).toHaveBeenCalledWith('/repo/docs/process.md')
    expect(within(activity).getByText('排队中的输入')).toBeTruthy()
    expect(within(activity).getByText(/另外在操作步骤可以把文件放在一起吗/)).toBeTruthy()
  })

  it('keeps every agent reply of one activity in order', () => {
    render(<ActivityTimeline activities={[{
      id: 'activity-1',
      title: '重跑缺失预测文件',
      sourceLabel: '用户请求',
      status: 'running',
      steps: [],
      replies: [
        { id: 'reply-1', text: '先确认缺失清单。', kind: 'commentary', entryIndex: 2, related: [] },
        { id: 'reply-2', text: '开始重跑 14 个国家。', kind: 'commentary', entryIndex: 6, related: ['运行脚本:rerun_predictions.py'] },
        { id: 'reply-3', text: '重跑完成：108 个文件已补齐。', kind: 'final', entryIndex: 20, related: [] },
      ],
    }]} />)

    const activity = screen.getByRole('article')
    expect(within(activity).getByText('Agent 回复 · 3 条')).toBeTruthy()
    expect(within(activity).getAllByText('进度说明')).toHaveLength(2)
    expect(within(activity).getAllByText('回复正文')).toHaveLength(1)
    const text = activity.textContent ?? ''
    const positions = ['先确认缺失清单。', '开始重跑 14 个国家。', '重跑完成：108 个文件已补齐。'].map(body => text.indexOf(body))
    expect(positions.every(position => position >= 0)).toBe(true)
    expect(positions).toEqual([...positions].sort((left, right) => left - right))
  })

  it('shows user images as bounded thumbnail previews', () => {
    render(<ActivityTimeline activities={[{
      id: 'activity-image',
      title: '请看一下这张卡',
      sourceLabel: '用户请求',
      status: 'running',
      steps: [],
      replies: [],
      images: [{ data: 'aGVsbG8=', mimeType: 'image/png' }],
    }]} />)

    const image = screen.getByRole('img', { name: '用户发送的图片 1' })
    expect(image).toHaveAttribute('src', 'data:image/png;base64,aGVsbG8=')
    expect(image.className).toContain('object-contain')
  })

  it('marks file steps as read or write and opens the file on click', () => {
    const onFileOpen = vi.fn()
    render(<ActivityTimeline onFileOpen={onFileOpen} activities={[{
      id: 'activity-1', title: '改阈值', sourceLabel: '用户请求', status: 'done', replies: [],
      steps: [
        { id: 'r', label: '读取文件', detail: 'eval.py', path: '/repo/eval.py', status: 'done', entryIndex: 1 },
        { id: 'w', label: '修改文件', detail: 'v1.yaml', path: '/repo/v1.yaml', status: 'done', entryIndex: 2 },
      ],
    }]} />)
    const read = screen.getByRole('button', { name: /eval\.py/ })
    const write = screen.getByRole('button', { name: /v1\.yaml/ })
    expect(within(read).getByText('读')).toBeTruthy()
    expect(within(write).getByText('写')).toBeTruthy()
    fireEvent.click(write)
    expect(onFileOpen).toHaveBeenCalledWith('/repo/v1.yaml')
  })

  it('opens the full user request in a reader window when the title is cropped', () => {
    const request = [
      '帮我分析一下中国的 ID drivers 的通过率 是不是真的是 0%',
      '-- CHN 身份证 / 驾照 线上供应商通过率核查',
      '-- 口径与我们离线评测一致：',
      '· 表：example_db.example_vendor_record（供应商记录快照）',
    ].join('\n')
    render(<ActivityTimeline activities={[{
      id: 'activity-1',
      title: '帮我分析一下中国的 ID drivers 的通过率 是不是真的是 0% -- CHN 身份证 / 驾照 线上供应商通过率核…',
      sourceLabel: '用户请求',
      status: 'running',
      steps: [],
      replies: [],
      request: { text: request, entryId: 'entry-1' },
    }]} />)

    // 标题本身也是入口，被截断时看得出来能点。
    const heading = screen.getByRole('heading')
    expect(heading.className).toContain('cursor-pointer')

    fireEvent.click(screen.getByRole('button', { name: '查看完整用户请求' }))
    const dialog = screen.getByRole('dialog', { name: '用户请求全文' })
    // 弹窗里读得到标题被截掉的部分，而且是原文分行，不是压成一行。
    expect(within(dialog).getByText(/线上供应商通过率核查/)).toBeInTheDocument()
    expect(within(dialog).getByText(/供应商记录快照/)).toBeInTheDocument()

    fireEvent.keyDown(document, { key: 'Escape' })
    expect(screen.queryByRole('dialog', { name: '用户请求全文' })).toBeNull()
  })

  it('keeps the request reader off when the whole request already fits on one line', () => {
    render(<ActivityTimeline activities={[{
      id: 'activity-1',
      title: '把阈值改成 0.82 再跑一遍',
      sourceLabel: '用户请求',
      status: 'done',
      steps: [],
      replies: [],
      request: { text: '把阈值改成 0.82 再跑一遍' },
    }]} />)

    expect(screen.queryByRole('button', { name: '查看完整用户请求' })).toBeNull()
    expect(screen.getByRole('heading').className).not.toContain('cursor-pointer')
  })

  it('reads a long follow-up in the same reader window', () => {
    const text = [
      '把 pt 换成最近 7 天，另外这两个口径要分开算：',
      '1. 身份证按 document_type in (\'ID_CARD\') 过滤后再算一次通过率；',
      '2. 驾照要把 DRIVING_LICENCE / DRIVERS_LICENSE 两种拼写都算进来；',
      '3. 两个口径都按天出，最后给一张对比表。',
    ].join('\n')
    render(<ActivityTimeline activities={[{
      id: 'activity-1',
      title: '再补一张对比表给我',
      sourceLabel: '用户请求',
      status: 'running',
      steps: [],
      replies: [],
      followUps: [{ id: 'follow-up-2', kind: 'comment', text, entryIndex: 2 }],
    }]} />)

    fireEvent.click(screen.getByRole('button', { name: '弹窗阅读' }))
    expect(screen.getByRole('dialog', { name: '批注全文' })).toBeInTheDocument()
  })

  it('shows model request failures merged into one line and marks the activity blocked', () => {
    render(<ActivityTimeline activities={[{
      id: 'activity-1',
      title: '帮我分析一下通过率',
      sourceLabel: '用户请求',
      status: 'blocked',
      steps: [],
      replies: [],
      errors: [{
        id: 'error-1',
        message: '429 status code (no body)',
        count: 4,
        occurrences: [
          { at: '2026-11-02 14:58:41', message: '429 status code (no body)' },
          { at: '2026-11-02 14:58:43', message: '429 status code (no body)' },
          { at: '2026-11-02 14:58:47', message: '429 status code (no body)' },
          { at: '2026-11-02 14:58:55', message: '429 status code (no body)' },
        ],
        firstAt: '2026-11-02 14:58:41',
        lastAt: '2026-11-02 14:58:55',
        entryIndex: 6,
      }],
    }]} />)

    const card = screen.getByRole('article')
    expect(within(card).getByText('受阻')).toBeInTheDocument()
    expect(within(card).getByText('×4')).toBeInTheDocument()
    expect(within(card).getByText('14:58:41 – 14:58:55')).toBeInTheDocument()
    // 空正文的请求不再说「尚无可确认的执行步骤」，而是明确说没拿到回复。
    expect(within(card).getByText('这条请求没有得到任何回复')).toBeInTheDocument()

    fireEvent.click(within(card).getByRole('button', { name: '查看全部' }))
    const dialog = screen.getByRole('dialog', { name: '模型请求失败详情' })
    expect(within(dialog).getByText(/第 1 次 · 14:58:41/)).toBeInTheDocument()
    expect(within(dialog).getByText(/第 4 次 · 14:58:55/)).toBeInTheDocument()
  })

  it('uses a single error row with a detail link when only one attempt failed', () => {
    render(<ActivityTimeline activities={[{
      id: 'activity-1',
      title: '把阈值改成 0.82 再跑一遍',
      sourceLabel: '用户请求',
      status: 'blocked',
      steps: [],
      replies: [],
      errors: [{
        id: 'error-1',
        message: 'timeout: request did not complete within 600s',
        count: 1,
        occurrences: [{ at: '2026-11-02 15:12:08', message: 'timeout: request did not complete within 600s' }],
        firstAt: '2026-11-02 15:12:08',
        lastAt: '2026-11-02 15:12:08',
        entryIndex: 3,
      }],
    }]} />)

    const card = screen.getByRole('article')
    expect(within(card).queryByText(/×/)).toBeNull()
    fireEvent.click(within(card).getByRole('button', { name: '详情' }))
    expect(screen.getByRole('dialog', { name: '模型请求失败详情' })).toBeInTheDocument()
  })

  it('merges consecutive bare activities with the same title into one expandable row', () => {
    const bare = (id: string, time: string) => ({ id, title: '继续目标', sourceLabel: '用户请求', startedAt: `2026-10-24 ${time}`, status: 'pending' as const, steps: [], replies: [] })
    render(<ActivityTimeline activities={[bare('a', '08:53:19'), bare('b', '09:13:19'), bare('c', '09:33:19')]} />)
    expect(screen.queryAllByRole('article')).toHaveLength(0)
    expect(screen.getByText('继续目标 × 3')).toBeTruthy()
    expect(screen.getByText('08:53 · 09:13 · 09:33')).toBeTruthy()
    fireEvent.click(screen.getByText('继续目标 × 3'))
    expect(screen.getAllByRole('article')).toHaveLength(3)
    fireEvent.click(screen.getByRole('button', { name: '收起这 3 条' }))
    expect(screen.queryAllByRole('article')).toHaveLength(0)
  })
})
