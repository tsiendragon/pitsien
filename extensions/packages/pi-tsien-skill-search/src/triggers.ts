/**
 * Chinese trigger words per skill, appended to the skill description at search time only.
 *
 * Skills are written in English, so a Chinese query otherwise has no term overlap with the
 * description. These strings were validated by probe: bilingual description reaches
 * top1 96.9% / top3 100% over 38 scenarios. They are never written back to SKILL.md.
 *
 * A skill missing here is indexed with its plain description (forward compatible).
 */
export const ZH_TRIGGERS: Record<string, string> = {
	certificates:
		"证书 证明证书 机器可验证 形式化验证 恒等式 多项式 不等式 有理 Gram 矩阵 SOS 平方和 精确有理数 精确见证 区间 arb 分支定界 认证 可检验",
	counterexample:
		"反例 找反例 构造反例 反例搜索 搜索程序 反驳 证伪 推翻 浮点命中 精确见证 失败搜索 证明卡住 设计搜索 标量 矩阵",
	literature:
		"查文献 文献 检索 引用 proof_cite 方法卡 method card 负结果 负搜索 新颖性 是否已有人证过 定理 已知结果 前人工作 来源 假设映射",
	"literature-review":
		"文献综述 综述 研究现状 方向调研 调研 研究空白 空白 选题 领域地图 定期追踪 新论文 进展 局限 机会 候选方向",
	"paper-peer-review":
		"审稿 红队审稿 模拟外审 外审 拒稿 拒稿理由 挑刺 苛刻审稿 投稿前 同行评审 攻击核心论点 创新性 证据 意义 期刊匹配",
	"paper-walkthrough":
		"伴读 伴读PDF 通俗讲解 讲解 推导解说 推导 逐步验算 验算 中文讲解 论文讲解 背景补充 读者起点",
	"project-hygiene":
		"目录规范 项目整理 整理项目 落盘 实验记录 补实验记录 迭代交接 归档 产物放置 项目检查 目录结构 交接",
	"proof-loop":
		"证明流程 完整证明流程 引理 定理证明 证明迭代 迭代 target 盲审 复审 审计 论文返修 返修 审稿意见 逐条回复 证明路线 开始证明 继续证明 手稿 稿件",
	"research-portfolio":
		"研究想法 idea 想法 候选课题 研究方向 课题 proposal 立项 选题 项目类型 优先级 项目状态 盘点 项目归档 接手",
	search:
		"有界构造搜索 构造搜索 有界搜索 搜索运行 恢复搜索 运行状态 候选 注册声明 项目评估器 独立验证 跑搜索",
	texlive:
		"排版 宏包缺失 宏包 xelatex 报错 texlive 安装 更新 ctex 中文文档 编译 PDF 版本冲突 Overleaf 模板 重复安装 缺样式文件",
};