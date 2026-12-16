---
name: forest-issue-batch
description: >-
  CodingOX/forest 仓库专属的「3 Issue 批次处理」标准工作流：拉取本批 3 个 GitHub Issue 并核查源码切片，
  调度固定双模型阵容（pi:cx/gpt-6.3-astra:high 红队边界审计 vs agy:gemini-4-carbon-high 架构与兼容审校）
  开展多轮对抗审阅直至达成一致，交流结束后自动关闭本次打开的右侧辩手窗格，再按共识落地修复与离线 MockWebServer 回归单测并完成 CI 离线测试验证。
  当位于 Herdr 环境（HERDR_ENV=1）时，自动复用/清理当前 tab 右侧占位窗格并拆屏实时可视化运行；
  非 Herdr 环境自动降级为并发无头对抗。
  当用户说「处理下一组 issue」「按批次处理 #xx/#yy/#zz」「用项目 skill 跑下一批」「触发下三个 issue」时必须使用。
---

# Forest 3-Issue 批次对抗审阅与实施工作流

本 Skill 固化 `CodingOX/forest` 仓库处理 `v1.9.0+` 批量 Issue 的端到端流程：**取单建模 → 双模型对抗达成共识 → 按共识实施 → 离线测试闭环 → 受控提交收尾**。

---

## 固定配置与授权边界

- **每批规模**：默认 **3 个 Issue / 批**（按 `docs/upstream-triage.md` 顺序或用户显式编号选取）。
- **锁定对抗阵容**（物理只读，不可修改仓库源码）：
  - **`astra`（严苛红队审计员）**：`pi` + `cx/gpt-6.3-astra:high`（专查并发/锁/句柄泄漏、异常吞没、状态机死角、协议与边界漏洞）。
  - **`carbon`（架构与兼容审校员）**：`agy` + `gemini-4-carbon-high`（专查 JDK 8 / v1.x 向后兼容、YAGNI 过度设计、OkHttp3 vs HttpClient 双后端对称性、测试覆盖盲区；发现硬伤可直接否决）。
  - 除非用户临时点名替换，否则**固定使用上述双模型阵容**（不使用 Opus）。
- **Herdr 自动拆屏、右侧清障与结束自动关窗授权**（免开局确认单）：
  - 当 `HERDR_ENV=1` 且本机存在 `~/.gemini/config/skills/agent-debate/scripts/herdr_round.py` 时，**直接自动执行右侧拆屏开跑**，无需暂停等待确认单。
  - **已获用户明确授权**：
    - 开局时若当前 tab 中裁判窗格（`$HERDR_PANE_ID`）右侧存在占位 pane（无论是否空闲），**可直接关闭右侧占位 pane 并重建整洁的上下均分双窗格**（上：`astra`，下：`carbon`）；
    - **对抗交流达成一致结束后，立即自动关闭本批使用的右侧两个辩手 pane**（关闭前须再次通过 `herdr pane layout --pane "$HERDR_PANE_ID"` 核验目标仍严格位于当前 tab 裁判右侧且不等于 `$HERDR_PANE_ID`）。
  - **不可逾越的安全硬红线**：
    - 严禁关闭裁判自身窗格（`$HERDR_PANE_ID`）或跨 tab / 跨 workspace 关闭任何窗格（由 `herdr_round.py --close-pane` 或关窗前布局校验强制把关）。
    - 全程传 `--no-focus`，不抢占用户当前焦点。
    - 严禁传 `--dangerously-skip-permissions`；若辩手进入 `blocked`（如目录信任/审批弹窗），立即停下向用户报告现场，绝不代按。
- **非 Herdr 降级**：
  - `HERDR_ENV != 1` 时，自动调用 `~/.gemini/config/skills/agent-debate/scripts/run_headless_round.py` 执行物理只读无头并发对抗；若本机未安装 `agent-debate`，降级为单路 `pi-review`（`cx/gpt-6.3-astra`, `--thinking high`）。
- **审阅产物目录**：统一写入 `<repo>/docs/reviews/batch-<批次号>-<issue列表>/`（`/docs/reviews/` 已在 `.gitignore` 忽略，不污染 `git status`）。

---

## 阶段一：取单、源码核验与方案起草

1. **读取 Issue 与仓库上下文**：
   - 遵循 `docs/agents/issue-tracker.md`，通过 `gh issue view <n> --json number,title,body,labels,comments` 读取本批 3 个 Issue 详情。
   - 按 `docs/agents/domain.md` 检查 `GLOSSARY.md` 与相关 `docs/adr/`，同步查看 `docs/upstream-triage.md` 确认上游出处与关联上下文。
2. **源码一线核验**：
   - 优先使用 `coderecall-search` 定位相关模块与调用链，再用 `read_file` 读取所有待改源码的精确行段。
   - 对照 [`references/forest-review-guardrails.md`](references/forest-review-guardrails.md) 逐项核对 JDK 8 基线、v1.x 兼容、双后端对称性、SLF4J-free 日志与离线测试要求。
3. **落盘审阅输入包（`RUN_DIR = docs/reviews/batch-<k>-<n1>-<n2>-<n3>`）**：
   - `code-context.md`：按 Issue 分组整理真实源码关键切片（附文件路径与行号），减少双模型重复全仓扫描，防止超时。
   - `plan-v1.md`：主控起草的完整修复方案，每个 Issue 必须包含：**根因证据（文件:行号）→ 修改清单与契约不变式 → 兼容与边界取舍 → 离线回归测试用例清单 → 编号待决焦点（`Q1..Qn`）**。

---

## 阶段二：环境探测与自动建场

先运行只读探测脚本（约 3~10 秒）：

```bash
AGENT_DEBATE_DIR="$HOME/.gemini/config/skills/agent-debate/scripts"
python3 "$AGENT_DEBATE_DIR/probe.py"
```

根据探测 JSON 自动路由（**不弹确认单，直接推进**）：

### 路径 A：Herdr 实时可视化模式（`in_herdr == true`）

1. 读取 `probe.py` 返回的 `herdr.right_panes[]` 与 `herdr.pi_integration_extension`。
2. 处理右侧窗格策略：
   - 若 `right_panes` 仅有 1 个且 `reusable == true` → 传 `--reuse-pane <pane_id>`；
   - 若 `right_panes` 存在任意占位 pane（`reusable == false` 或数量 > 1）→ 对每个右侧 pane 传 `--close-pane <pane_id>`（按用户授权直接清理占位后重建干净的 50/50 上下双窗格）；
   - 若 `right_panes` 为空 → 直接自动右侧拆屏。
3. 执行建场：

```bash
python3 "$AGENT_DEBATE_DIR/herdr_round.py" --setup \
  --run-dir "$RUN_DIR" \
  --referee-pane "$HERDR_PANE_ID" \
  --cwd "$PWD" \
  --debater "astra=pi:cx/gpt-6.3-astra:high" \
  --debater "carbon=agy:gemini-4-carbon-high" \
  --effort high \
  --pi-ext "<herdr.pi_integration_extension>" \
  [--reuse-pane <id> | --close-pane <id> ...]
```

> 说明：`astra` 与 `carbon` 均以 `high` 深度推理运行（配合 `references/prompt-templates.md` 文件探索预算避免无界全仓扫描）；`herdr_round.py` 自动生成 `agy-readonly-settings.json` 并为 `pi` 补回 `-e herdr-agent-state.ts`。

4. 若 `all_ok == false`（任一方 `blocked` / 启动失败），读取输出中的 `visible_output` 原样向用户汇报并停止，绝不盲目重试。

### 路径 B：非 Herdr 无头并发模式（`in_herdr == false`）

先调用 `probe.py --ping pi:cx/gpt-6.3-astra agy:gemini-4-carbon-high` 确认连通性，再直接进入阶段三，使用 `run_headless_round.py` 并发调度（spec 中设置 `astra` `thinking: "high"` + `carbon` `effort: "high"`）。

---

## 阶段三：双模型对抗审阅与早停收敛（上限 3 轮）

提示词模板见 [`references/prompt-templates.md`](references/prompt-templates.md)。

> ⚠️ **防竞态硬约束**：每一轮都必须先完成全部 `prompt-r<k>-astra.md`、`prompt-r<k>-carbon.md`（以及无头模式 `spec-r<k>.json`）落盘并收到写入回执后，**在下一轮工具调用**才执行调度脚本；严禁同批次并行写提示词与跑脚本。

### Round 1：盲审独立立论（防锚定）

- 两方互相不可见，分别审阅 `plan-v1.md` + `code-context.md`（并可只读查阅仓库源码核实）。
- Herdr 调度命令（`NotificationTimeoutSeconds` 建议设为 `460`，单轮超时 `420` 秒）：

```bash
python3 "$AGENT_DEBATE_DIR/herdr_round.py" \
  --run-dir "$RUN_DIR" \
  --round 1 \
  --pane "astra=<P_ASTRA>" \
  --pane "carbon=<P_CARBON>" \
  --timeout 420
```

- 无头调度命令：

```bash
python3 "$AGENT_DEBATE_DIR/run_headless_round.py" \
  --run-dir "$RUN_DIR" \
  --round 1 \
  --spec "$RUN_DIR/spec-r1.json" \
  --cwd "$PWD" \
  --timeout 420
```

### 主控独立核验与修订 `plan-v2.md`

- 逐条阅读 `r1-astra.md` 与 `r1-carbon.md`，**亲自查源码验证每条指控**，剔除幻觉与过设计建议。
- 将成立的 P0/P1 吸收为 `plan-v2.md`，同时客观整理「已采纳变更清单」与「两方分歧 / 待复核焦点清单（禁止主控提前替辩手定调）」。
- **早停检查 1**：若两方 R1 均报 `0 P0` 且 `0 P1` 且无实质分歧，直接锁定共识进入阶段四。

### Round 2：增量交叉对抗与复核

- 将 `plan-v2.md` + 对方 R1 核心观点路径交给双方，要求仅就增量修改与未对齐分歧交锋，明确给出**残留 P0/P1 清单**与**是否放行实施（PASS / REVISE）**。
- **早停硬门禁**：若 R2 双方均报 `0 P0` 且无残留实质 P1 分歧 → **立即收敛锁定最终方案，进入阶段四**（不强凑第 3 轮）。
- 若仍有 P0 或实质 P1 分歧，修订 `plan-v2.1.md` 并执行 **Round 3 终裁复核**；若 3 轮后仍存在不可调和的架构权衡（如行为兼容性取舍），暂停并列出选项交由用户拍板。
- **交流结束自动关窗**：在 Herdr 模式下，一旦达成共识锁定最终方案（离开阶段三进入阶段四前），立即核对 `herdr pane layout --pane "$HERDR_PANE_ID"` 确认本批辩手 pane（`P_ASTRA`、`P_CARBON`）仍位于当前 tab 裁判右侧且不等于 `$HERDR_PANE_ID`，并自动执行 `herdr pane close <pane_id>` 关闭它们，恢复清爽工作区。

---

## 阶段四：按共识落地修复与离线验证

1. **严格按共识编码**：
   - 遵守 `references/forest-review-guardrails.md`：JDK 8 兼容语法、核心逻辑与状态机转换写简体中文注释、不引入直接 SLF4J 硬依赖、保持双后端行为对称。
2. **补齐离线回归测试**：
   - 每个 Issue 至少新建/补充对应离线测试类（`TestIssue<N>*Fixes.java`），使用本地 `MockWebServer` / 纯内存桩覆盖两方对抗中暴露的每个边界条件与双后端路径。
3. **分级测试门禁（必须显式传 `-DskipTests=false`）**：
   - **L1 精准回归**：新回归测试类 + 受影响历史测试类。
   - **L2 核心全量**：`mvn -B -ntp test -pl forest-core -DskipTests=false`。
   - **L3 跨模块与 CI 生态矩阵**（凡改动公共 API、序列化、响应/连接生命周期或下游模块时必跑）：
     ```bash
     mvn -B -ntp install -DskipTests
     mvn -B -ntp test -pl forest-jaxb,forest-jakarta-xml,forest-solon-plugin -DskipTests=false
     mvn -B -ntp test -pl forest-reactor -DskipTests=false -Dtest="MonoTest"
     mvn -B -ntp test -pl forest-spring -DskipTests=false -Dtest="ClientFactoryBeanRoleTest"
     mvn -B -ntp test -pl forest-test/forest-spring-boot-test -DskipTests=false
     mvn -B -ntp test -pl forest-test/forest-spring-boot3-test -DskipTests=false
     ```

---

## 阶段五：收尾交付与可控发布

1. **窗格与产物核对**：确认本批 Herdr 辩手窗格已在阶段三结束后自动关闭（若因异常熔断未关闭则如实列出 pane ID），并在最终汇报中给出审阅归档路径 `$RUN_DIR`。
2. **输出结构化结果**：包含对抗轮次与关键拦截摘要、3 个 Issue 的源码与单测变更链接、完整离线验证结果。
3. **默认不私自提交/推送/关单**：汇报后引导用户确认是否执行 `grouped-commit`、更新 `docs/upstream-triage.md`、`git push` 并按 `docs/agents/issue-tracker.md` 评论关闭本批 3 个 GitHub Issue（除非用户本轮明确提前授权）。
