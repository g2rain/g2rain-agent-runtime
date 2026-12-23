# g2rain-agent-runtime Skill Contract 规范

本文档定义 Skill 的组成和 `skill_contract` 的全部属性：每个属性的含义、取值、默认值、运行时由谁使用、违反时会发生什么。内容以当前代码实现为准。

按本规范编写 Skill 的操作步骤、模板和检查清单见 [SKILL_AUTHORING_GUIDE.md](SKILL_GUIDE.md)。

---

## 目录

1. [Skill 的组成](#1-skill-的组成)
2. [契约结构总览](#2-契约结构总览)
2.1. [契约格式版本](#21-契约格式版本)
3. [根属性](#3-根属性)
4. [tools：工具契约](#4-tools工具契约)
5. [args：参数契约](#5-args参数契约)
6. [success / error / extracts / verify](#6-success--error--extracts--verify)
7. [inputs：节点输入](#7-inputs节点输入)
8. [outputs：节点产出](#8-outputs节点产出)
9. [取值表达式](#9-取值表达式)
10. [完成目标与完成判定](#10-完成目标与完成判定)
11. [平台字段](#11-平台字段)
12. [内置工具](#12-内置工具)
13. [工具调用处理链](#13-工具调用处理链)
14. [写工具：审批、幂等与核实](#14-写工具审批幂等与核实)
15. [委派](#15-委派)
16. [装载校验](#16-装载校验)
17. [错误码](#17-错误码)
18. [枚举汇总](#18-枚举汇总)
19. [解析规则与未生效属性](#19-解析规则与未生效属性)

---

## 1. Skill 的组成

### 1.1 数据来源

Skill 配置在 agent-studio 的两张表中，Runtime 每轮通过 studio 接口加载。

| 表 | 关键字段 | 作用 |
|---|---|---|
| `agent_profile` | `agent_code`、`agent_name`、`identity_desc`、`mission_desc`、`boundary_desc`、`style_desc`、`principle_desc`、`status` | 数字员工：身份、职责、边界、风格、原则 |
| `skill_profile` | `agent_id`、`skill_key`、`skill_name`、`semantic_desc`、`skill_manual`、`skill_contract`、`status` | 技能：所属数字员工、说明、操作手册、契约；可调用的业务工具即契约 `tools` 的键（见 1.3） |

只有 `status=ACTIVE` 的数字员工与 Skill 会被加载。`semantic_desc`、`skill_manual` 与画像的写法见 [SKILL_GUIDE.md](SKILL_GUIDE.md) 第 3 节。

### 1.2 各字段的用途

| 字段 | 用在哪里 | 写作要求 |
|---|---|---|
| `agent_profile.*_desc` | 路由时用 `mission_desc`（为空用 `identity_desc`）选数字员工；选定后五段描述进入规划和节点提示词 | 写清职责边界，不写能力清单 |
| `skill_key` | 技能唯一标识；规划、委派、`inputs.provider` 都用它引用技能 | 小写、点分，如 `cms.article.lifecycle` |
| `skill_name` | `semantic_desc` 为空时作为技能短描述 | 简短名称 |
| `semantic_desc` | 意图判定的技能目录、规划阶段的候选筛选、前置节点标题 | 一段话说明"适用于什么、不负责什么"，供模型选择技能 |
| `skill_manual` | 规划出图的提示词、节点执行的提示词（`node_goal.skillManual`） | 目标、业务规则、前置与产出，供模型执行时遵守 |
| `skill_contract` | Runtime 的确定性约束：参数从哪来、何时算成功、何时可完成；根属性 `version` 声明格式版本 | 本规范的主体，见 [2.1](#21-契约格式版本) |
| `toolNames` | 节点可调用的业务工具集合 | 只写业务工具，不写内置工具 |

### 1.3 toolNames 与 contract.tools 的关系

| 规则 | 说明 |
|---|---|
| 工具清单即契约 `tools` 的键 | Studio 从契约 `tools` 的键产出本轮 `toolNames`；二者同源 |
| 可调用范围以 `toolNames` 为准 | 节点可见工具 = 全部内置工具 + `toolNames` 中的业务工具。调用其他工具返回 `CATALOG_DENIED` |
| `contract.tools` 配置工具契约 | 只对 key 与工具名完全相等的工具生效；未配置的工具仍可调用，按默认规则处理（只读、无业务判定、无参数约束） |
| 本体模式值可为 `{}` | 本体模式下 `tools` 的值可为空对象，只表示「用这个工具」 |
| 提示词中的工具目录 | 只列出内置工具和在 `contract.tools` 中配置过的业务工具。未配置的工具模型仍能看到函数定义，但没有契约说明 |

---

## 2. 契约结构总览

```text
skill_contract
├── version                 契约格式版本（必填，主版本.次版本）
├── mode                    执行模式
├── delegatable             能否被委派
├── target                  默认完成目标（写工具）
├── source                  动作语义来源（必填；type 决定 tools 来自契约自身或扩展）
├── inputs.<name>           节点输入
│   ├── from
│   ├── required
│   └── provider
├── outputs.<name>          节点产出
│   ├── type / fields / minItems / hint
│   ├── required
│   ├── share
│   ├── entity { type, id, name, scalar }
│   ├── sources
│   ├── constant
│   └── sensitive
└── tools.<toolName>        工具契约
    ├── label
    ├── sideEffect
    ├── confirm
    ├── idempotencyKey[]
    ├── args.<paramPath>    参数契约
    │   ├── from / const / when
    │   ├── sources
    │   ├── required
    │   ├── enum
    │   ├── missing { action, tool, message }
    │   ├── sensitive
    │   ├── label
    │   └── entity
    ├── success { path, op, value }
    ├── error { code, message }
    ├── extracts[] { key, path, fields, entity, refs }
    ├── verify { tool, args }
    └── returnDirect        直接作答的答复路径
```

---

## 2.1 契约格式版本

契约格式版本描述 Runtime 能否理解这份 `skill_contract` 的结构，与动作语义版本标记（`spec_pins`）无关。版本写在契约 JSON 根属性 `version` 上；Studio 只存储契约，不理解格式版本。

| 项 | 规则 |
|---|---|
| 位置 | 契约根属性 `version`（必填，字符串） |
| 格式 | `主版本.次版本`，两段均为非负整数；第一版为 `1.0`。缺少或格式非法不做猜测 |
| 合法取值 | 以本节「版本历史」表为准；Runtime 改契约格式时，同一次提交修改 `ContractVersion.CURRENT` 并在表中加一行 |
| Runtime 接受条件 | 契约主版本 = Runtime 主版本，且契约次版本 ≤ Runtime 次版本；当前写死支持 `1.0`（`ContractVersion.CURRENT`） |
| 升主版本 | 字段改名、删除或含义改变等不兼容修改：`1.x` → `2.0`；契约数据用脚本整体迁移，Runtime 不保留旧主版本处理代码 |
| 升次版本 | 兼容新增（如新增可选字段）：`1.0` → `1.1` |
| 检查时机 | `DefaultBundleLoader` 解析契约后立刻检查根属性 `version`；不通过即本轮失败（不跳过该技能） |
| 报错 | 缺少或非法 → `CONTRACT_VERSION_INVALID`（`agent_runtime.42261`）；契约主版本更低 → `CONTRACT_VERSION_OUTDATED`（`42262`）；契约更高 → `CONTRACT_VERSION_AHEAD`（`42263`） |

### 版本历史

| 版本 | 说明 |
|---|---|
| `1.0` | 初始格式 |

---

## 3. 根属性

| 属性 | 类型 | 默认 | 含义 | 运行时行为 |
|---|---|---|---|---|
| `version` | String | 无（必填） | 契约格式版本，`主版本.次版本` | 装载时对照 `ContractVersion.CURRENT`；不通过则本轮失败，见 [2.1](#21-契约格式版本) |
| `mode` | `REACT` / `PLAN` | `REACT` | 执行模式 | 规划时候选技能只有一个且为 `REACT` → 跳过大模型规划，直接生成单节点图；否则由大模型规划 |
| `delegatable` | boolean | `false` | 能否被其他节点委派调用 | 为 `true` 时进入同一数字员工的委派目录；要求 `tools` 中没有写工具 |
| `target` | String | 无 | 默认完成目标：本技能的一个写工具名 | 规划未给节点指定完成目标时采用（见第 10 节）；只做一种写操作的技能配置，承担多种操作的技能留空 |
| `source` | Object | 必填 | 动作语义来源声明，字段见 `SpecSourceField`：`type` 必填，取值见 `SpecSourceType`（`CONTRACT`、`ONTOLOGY`）；`ONTOLOGY` 时 `ontology` 必填、`usages` 可选 | `CONTRACT`：用契约自己的 `tools`。`ONTOLOGY`：由该类型的 `SpecSource` 实现返回的 `tools` **整体替换**契约的 `tools`，并把返回的版本标记 `pin` 记到任务；如 `{"type": "ONTOLOGY", "ontology": "cms", "usages": {…}}`。缺 `type`、`type` 不在枚举内、类型无对应实现或加载失败：该技能不可用，**不退回**契约自带的 `tools`。同一类型只能有一个实现，重复注册启动失败 |
| `inputs` | Map | `{}` | 节点开始时绑定的输入 | 见第 7 节 |
| `outputs` | Map | `{}` | 节点允许写入的产出 | 见第 8 节 |
| `tools` | Map | `{}` | 各业务工具的契约 | 见第 4 节 |

---

## 4. tools：工具契约

key 为工具名，必须与 `toolNames` 中的名称完全一致。

| 属性 | 类型 | 默认 | 含义 | 运行时行为 |
|---|---|---|---|---|
| `label` | String | 无 | 工具展示名 | 工具开始时作为过程提示下发给客户端（为空时依次取 MCP 工具标题、"正在处理"）；投影进提示词的工具目录 |
| `sideEffect` | `NONE` / `WRITE` | `NONE` | 是否有副作用 | `WRITE` 时启用审批、预登记、去重、结算（见第 14 节） |
| `confirm` | Boolean | `WRITE` 为 `true`，`NONE` 为 `false` | 是否需要用户确认 | 只能在 `WRITE` 上配置为 `true`。设为 `false` 还需同时加入配置 `state.write-confirm-bypass-tools` 才真正免审批 |
| `idempotencyKey` | List<参数路径> | `[]` | 幂等键由哪些参数组成 | 用于判断"是不是同一个写操作"（见 14.2） |
| `args` | Map | `{}` | 参数契约 | 见第 5 节 |
| `success` | Object | 无 | 业务成功条件 | 见 6.1。选填；不配置时不做业务判定，按成功处理 |
| `error` | Object | 无 | 业务失败时错误码、错误信息所在路径 | 见 6.2 |
| `extracts` | List | `[]` | 从结果中抽取的语义片段 | 见 6.3 |
| `verify` | Object | 无 | 写结果不确定时的回查方式 | 见 6.4 |
| `returnDirect` | String（响应路径） | 无 | 直接作答：工具结果就是节点的最终答复，如 `data.answer` | 业务成功且该路径取到非空文本时，以该文本按 finish 的完成判定（10.2）完成节点，不再回到模型；判定未通过或取不到文本时照常进入下一轮。只允许 `NONE` 工具。适用于下游已生成答复的工具（如知识问答）。规划会得知该技能得到答复后节点即结束，目标中的其他部分放到别的节点 |

---

## 5. args：参数契约

### 5.1 参数路径

key 为参数路径，点分写法，`[]` 表示数组中的每一项：

| 写法 | 含义 |
|---|---|
| `title` | 顶层参数 |
| `orderInfo.taxNo` | 嵌套参数 |
| `lines[].goodsCode` | 数组每一项的字段 |

只有在 `args` 中列出的参数受契约约束；工具 schema 中有、但 `args` 中没列的参数，由模型自由填写。

### 5.2 属性

| 属性 | 类型 | 默认 | 含义 |
|---|---|---|---|
| `from` | String | 无 | 取值表达式（见第 9 节）。取到值时**总是覆盖**模型给的值。与 `const` 互斥 |
| `const` | JSON | 无 | 常量，总是覆盖模型给的值。与 `from` 互斥 |
| `when` | `ALWAYS` / `UNIQUE` | `ALWAYS` | `from` 的绑定条件（见 5.4） |
| `sources` | List<SourceType> | `[]` | 没有 `from`/`const` 时，参数值允许的来源（见 5.3）。**只对写工具生效**；查询工具不核验来源 |
| `required` | Boolean | `true` | 是否必填。缺值时按 `missing` 处理；为 `false` 时缺值直接放行 |
| `enum` | List<String> | `[]` | 允许的取值。不匹配时拒绝调用，返回 `ARG_REJECTED` |
| `missing` | Object | `{action: ASK_USER}` | 必填参数缺值时的处理（见 5.5） |
| `sensitive` | boolean | `false` | 敏感参数：在参数摘要、审批文案中打码 |
| `label` | String | 无 | 参数展示名：用于审批文案（"标签：值"）、追问字段名、工具目录 |
| `entity` | String | 无 | 参数指向的实体类型，与抽取项 `entity.type` 同名（如 `article`）。配置后 `EVIDENCE`、`PRIOR_TASK` 来源按该类型对象的标识精确比对；审批文案按该类型查对象名称 |

### 5.3 参数值的判定流程

Runtime 按以下顺序处理每个列在 `args` 中的参数（`ParamContractInterceptor`）：

**第一步：绑定**

- 有 `const` → 写入常量，来源记为 `CONTRACT`，结束。
- 有 `from` 且取到值 → 覆盖模型的值，来源记为表达式对应的类型（见第 9 节）。

**第二步：缺值处理**

参数没有值时：

- `required=false` → 放行；
- 否则按 `missing.action` 处理。

**第三步：来源判定（只对写工具执行）**

仅写工具（`sideEffect=WRITE`）在参数有值时判断可信来源；查询工具跳过本步，`sources` 不起作用：

| 情况 | 判定 |
|---|---|
| 有 `from`/`const`，且第一步绑定成功 | 绑定的来源 |
| 有 `from`/`const`，但绑定没取到值（值来自模型） | `MODEL` |
| 没有 `from`/`const` | 按 `sources` 顺序逐个匹配，见下表；都不匹配则为 `MODEL` |

| sources 中的值 | 匹配条件 |
|---|---|
| `USER` | 当前缺参追问断点（`MISSING_INPUT`）的 `expectedFields` 包含该参数；或最近对话中某条用户消息（归一化、去空白、小写后）包含该值（值长度 ≥ 2）；值首尾为英文字母或数字时，命中处前后不能紧挨英文字母或数字（「2012」中不认「12」），原文空白处视为边界 |
| `EVIDENCE` | 值与本节点或任一上游节点（沿依赖边追溯，含委派）某条成功证据的抽取内容中的某个值完全相等；参数配置了 `entity` 时，改为值等于这些证据中该类型实体的标识，或等于抽取项 `refs` 中指向该类型的字段的值。`builtin_evidence_read` 与来源核验都按此节点/上游范围校验；越界的 evidenceId 会被拒绝 |
| `NODE_OUTPUT` / `SHARED` / `SESSION` | 以参数路径为键，在对应数据中查到相同的值 |
| `PRIOR_TASK` | 值等于任务前情中某个实体的 id（实体来自查询或保存结果中配置了 `entity` 的抽取项）；参数配置了 `entity` 时还要求类型一致；配置了 `from: prior.*` 时按该路径比对 |
| `PLATFORM` / `CONTRACT` | 不会匹配（这两类来源只能通过 `from`/`const` 产生） |
| `MODEL` | 总是允许 |

**第四步：拒绝模型编造（只对写工具执行）**

仅写工具：判定结果为 `MODEL`，且 `sources` 不包含 `MODEL` 时：

- `sources` 包含 `USER` → 转为向用户追问；
- 否则拒绝调用，返回 `PARAM_PROVENANCE_REJECTED`，观测的"下一步"给出追问、先调查询工具或失败。

查询工具不做来源核验，也不因「模型填写」拒调。

**第五步：枚举校验**

配置了 `enum` 且值不在其中 → 拒绝调用，返回 `ARG_REJECTED`，并告诉模型可选值。

由此得出的写法规则：

| 想要的效果 | 写法 |
|---|---|
| 参数由平台、上游、共享值确定，模型不能改 | `from` |
| 参数固定 | `const` |
| 优先自动绑定，取不到时允许模型填写 | `from` + `sources: ["MODEL"]` |
| 必须是用户说过的值 | `sources: ["USER"]` |
| 必须来自工具查询结果 | `sources: ["EVIDENCE"]`，可配合 `missing: CALL_TOOL` |
| 模型可以自由填写 | 不在 `args` 中列出，或 `sources: ["MODEL"]` |

注意（以下两条只针对写工具）：

- 列在 `args` 中、没有 `from`/`const`、`sources` 为空的参数，模型的值总会被拒绝。
- `from` + `sources: ["USER"]`（不含 `MODEL`）在绑定失败时会反复追问，因为追问得到的值仍然来自模型。

### 5.4 when：绑定条件

| 值 | 含义 |
|---|---|
| `ALWAYS` | 取到值就绑定 |
| `UNIQUE` | 只在候选唯一时绑定：`evidence.*` 表达式要求取到的值是长度为 1 的数组（绑定的是数组本身）；其他表达式要求路径中第一个 `[` 之前的数组长度为 1 |

数组模板：参数路径和 `from` 都包含 `[]` 时，按下标逐项填充，只填模型没给值的下标。`evidence.*` 也支持：先按抽取键取一条证据的抽取内容，再逐行展开，所有行都来自同一次调用结果，行与行一一对应。例如开票明细逐行取自订单查询：

```json
"invoiceDetailList[].goodsName":  { "from": "evidence.order_lines[].goodsName" },
"invoiceDetailList[].totalPrice": { "from": "evidence.order_lines[].amount" }
```

### 5.5 missing：缺值处理

| 属性 | 默认 | 含义 |
|---|---|---|
| `action` | `ASK_USER` | 缺值时的动作 |
| `tool` | 无 | `action=CALL_TOOL` 时先调用的工具。必须在 `toolNames` 中，且不能是参数所属的工具本身 |
| `message` | 无 | `action=FAIL` 时的失败说明 |

| action | 行为 | 返回码 | 观测中的"下一步" |
|---|---|---|---|
| `ASK_USER` | 拒绝本次调用，要求模型向用户追问 | `PARAM_PROVENANCE_ASK_USER` | 调用 `builtin_node_follow_up` 询问 |
| `CALL_TOOL` | 拒绝本次调用，要求先调用 `tool` 获取数据 | `PARAM_PROVENANCE_CALL_TOOL` | 先调用 `tool` 查到值再调用 |
| `FAIL` | 拒绝本次调用，节点应失败 | `PARAM_PROVENANCE_FAIL` | 调用 `builtin_node_fail` 说明原因 |

多个参数同时有问题时，处理优先级为：立即拒绝 > `FAIL` > `CALL_TOOL` > `ASK_USER`。

`missing` 只对 `required=true` 的参数生效。`action=CALL_TOOL` 但 `tool` 为空时，缺值会被放行。

---

## 6. success / error / extracts / verify

### 6.1 success：业务成功条件

| 属性 | 类型 | 含义 |
|---|---|---|
| `path` | String | 响应 JSON 中的点分路径 |
| `op` | SuccessOp | 比较方式（必填） |
| `value` | JSON | 期望值；`IN` / `NOT_IN` 时为数组 |

| op | 判定 |
|---|---|
| `EQ` | 相等。两边都能转成数字时按数值比较（`200` 等于 `"200"`），否则按字符串比较 |
| `NE` | 不相等 |
| `IN` | 属于 `value` 数组 |
| `NOT_IN` | 不属于 `value` 数组 |
| `TRUTHY` | 非 null、非 false、非 0、非空串、非 `"0"` / `"false"`、非空容器 |
| `EXISTS` | 路径存在（值为 null 也算） |

规则：

- 配置了 `success` 而响应为空 → 业务失败。
- 未配置 `success` → 只要调用层不报错即视为成功，不做业务判定。
- MCP 工具结果为纯文本时无路径可判，不配置即可。
- 业务失败时，证据状态为 `SUCCESS`、`businessOk=false`，模型收到失败观测。

### 6.2 error：错误信息路径

| 属性 | 含义 | 取不到时 |
|---|---|---|
| `code` | 业务错误码所在路径 | 使用 `TOOL_BUSINESS_FAILED` |
| `message` | 错误信息所在路径 | 使用整个响应 JSON（截断） |

### 6.3 extracts：语义抽取

| 属性 | 必填 | 含义 |
|---|---|---|
| `key` | 建议 | 抽取项名称，供 `evidence.<key>` 表达式和 `evidence.<key> exists` 条件引用；为空时以 `path` 计数 |
| `path` | 是 | 响应中的路径，如 `data`、`data.records` |
| `fields` | 否 | 用于计数：`path` 指向对象时，任一字段有值算 1 条 |
| `entity` | 否 | 实体识别：`{type, id, name, scalar}`，`id`/`name` 填字段名（默认 `id`、`name`）。对 `path` 下的对象或数组每一项生成实体；值为标量时按 `scalar` 命名成字段（如保存接口只回主键时 `"scalar":"id"`），未配 `scalar` 则标量不成实体。写工具以入参为底、返回为准合并后再按字段名取 id、name，其余简单值字段进入实体属性 |
| `refs` | 否 | 关联字段：`{字段名: 实体类型}`，如 `{"categoryId":"category"}`，表示该字段的值是另一类对象的标识。只用于认定参数来源，不生成实体 |

抽取结果的用途：

| 用途 | 说明 |
|---|---|
| 条数 | `path` 指向数组时为数组长度，指向对象时为 0 或 1 |
| 空结果 | 所有抽取项条数都为 0 时，证据 `empty=true`；没有 `extracts` 时按响应结构判断是否为空 |
| 取值 | `evidence.<key>.<路径>` 在 `path` 子树上取值 |
| 实体 | 写入会话实体索引，可在后续任务通过前情引用 |

### 6.4 verify：写结果回查

写工具结果不确定（超时、网络异常等）时，用一个只读工具回查是否已生效。

| 属性 | 含义 |
|---|---|
| `tool` | 回查工具名。必须在 `contract.tools` 中、`sideEffect=NONE`，并且在 `toolNames` 中 |
| `args.<k>` | 回查参数。只支持 `const` 和 `from: "call.<路径>"`（取原写操作的请求参数）；为空时把原请求整体传入 |

回查结果按回查工具自身的 `success` 判定：成功 → 写操作记为成功；失败 → 记为失败。因此回查工具在"查不到记录"时必须判定为业务失败（通过 `success` 配置），否则会被误判为写成功。

---

## 7. inputs：节点输入

节点开始执行时，按 `inputs` 绑定节点输入，只补不覆盖。

| 属性 | 类型 | 默认 | 含义 |
|---|---|---|---|
| `from` | String | 无 | 取值表达式 |
| `required` | Boolean | `true` | 取不到值时，在提示词中标记为缺失（不阻止执行） |
| `provider` | String | 无 | 提供该输入的技能 `skill_key`。规划时会在本节点前插入一个前置节点执行该技能 |

`from` 支持的写法：

| 写法 | 取值 |
|---|---|
| `session.<key>` | 会话级共享值 |
| `shared.<key>` | 任务级共享值 |
| `outputs.<key>` | 上游已完成节点的产出 |
| `prior.<type>` | 前情中最近一个该类型实体的展示名 |
| `prior.<type>.<attr>` | 前情中最近一个该类型实体的属性；`id` 取实体 id |
| 不写或其他前缀 | 取最近一个已完成上游节点的同名产出 |

`provider` 规则：

- 不能是自身，必须属于同一数字员工。
- `from` 为 `shared.` / `session.` 且值已存在时，不插入前置节点。
- 由 provider 自动补入的前置节点，其声明的所有共享产出都已存在时，执行时直接跳过（`SKIPPED`）；规划器显式安排的节点照常执行。

---

## 8. outputs：节点产出

节点产出由模型调用 `builtin_output_set` 写入，是节点的正式结果，可被下游节点、共享值和实体索引使用。声明了 `outputs` 后，只允许写入声明过的键。

| 属性 | 类型 | 默认 | 含义 | 运行时行为 |
|---|---|---|---|---|
| `type` | `VALUE` / `LIST` | `VALUE` | 值类型 | `LIST` 必须配置 `fields`；投影进提示词 |
| `fields` | List<String> | `[]` | 列表项字段 | 投影进提示词 |
| `minItems` | int | 1 | 最少条数 | 投影进提示词 |
| `hint` | String | 无 | 写入说明 | 投影进提示词 |
| `required` | Boolean | `true` | 完成前是否必须写入 | 完成时检查：必须已写入、非空，且来源合法 |
| `share` | `TASK` / `SESSION` | 无 | 共享范围 | 节点完成时写入 `shared.<key>` 或 `session.<key>` |
| `entity` | Object | 无 | 实体识别 `{type, id, name, scalar}` | 节点完成时生成实体：值为对象时按 `id`/`name` 字段名取（默认 `id`、`name`）；值为标量时按 `scalar` 命名成字段后再取 |
| `sources` | List<SourceType> | `[]` | 允许的来源 | 写入和完成时校验；为空表示除 `MODEL` 外都允许；`MODEL` 永远不允许 |
| `constant` | JSON | 无 | 常量 | 来源为 `CONTRACT` 时，值必须等于它 |
| `sensitive` | boolean | `false` | 敏感产出 | 值随产出流向下游输入与共享值时一并标记；提示词中显示为 `***`，`builtin_output_set` 的参数摘要中打码；下游参数绑定仍取原值 |

约束：

- 产出的 key 不能与平台字段同名（如 `userId`、`organId`、`name`，见第 11 节）。
- 共享值只能通过 `share` 写入，这是 `shared.*`、`session.*` 表达式取值的唯一来源。

---

## 9. 取值表达式

`args.<p>.from` 使用以下前缀：

| 前缀 | 取值来源 | 记录的来源类型 |
|---|---|---|
| `inputs.<路径>` | 本节点已绑定的输入 | `NODE_OUTPUT` |
| `outputs.<路径>` | 本节点已写入的产出 | `NODE_OUTPUT` |
| `shared.<路径>` | 任务级共享值 | `SHARED` |
| `session.<路径>` | 会话级共享值 | `SESSION` |
| `prior.<type>.<attr>` / `prior.<type:id>.<attr>` | 前情实体：按类型取最近一个，或按 `type:id` 精确取；`attr` 为 `id`、`displayName` 或实体属性 | `PRIOR_TASK` |
| `platform.<字段>` | 本轮登录身份（见第 11 节） | `PLATFORM` |
| `evidence.<key>[.<路径>]` | 证据抽取内容 | `EVIDENCE` |

`evidence.<key>[.<路径>]` 的解析过程：

1. 取本节点及全部上游节点（沿依赖边追溯，含委派）的成功证据（业务成功，包括空结果）：本节点优先，上游由近到远，同一节点内较新的在前。
2. 在证据所属工具的 `extracts` 中找到 `key` 相同的抽取项。
3. 在该抽取项的 `path` 子树上按 `<路径>` 取值。

`key` 取到第一个 `.` 为止，所以数组下标要写在 key 之后，例如 `evidence.tag_list.0.id`（取第一个元素的 id）。

`call.<路径>` 只用于 `verify.args`，表示原写操作的请求参数。

未知前缀会使整个 Skill 加载失败。

---

## 10. 完成目标与完成判定

### 10.1 节点完成目标

完成目标（`target`）是节点要完成的那一次写操作对应的写工具。它落在任务图节点上，按以下顺序取值：

| 顺序 | 来源 | 说明 |
|---|---|---|
| 1 | 规划输出 | 规划模型按本轮目标给节点指定；必须是该技能的写工具（`tools` 中 `sideEffect: WRITE` 且在 `toolNames` 内），否则丢弃 |
| 2 | 契约 `target` | 规划未指定（单候选直接出图、规划失败走保底、或模型未填）时采用；同样须是该技能的写工具 |
| 3 | 实际写调用 | 节点仍无目标时，执行中第一次发起的写调用（无论是否被拦下）成为目标，并标记 `targetClaimed`；在它写成功（或仍在进行、有待确认的写调用）之前，下一次发起的其他写调用替换它。它可能只是前置写操作，GoalGate 会交模型核验目标是否达成 |

纯查询节点没有完成目标。一个节点最多一个完成目标；多个写操作由规划拆成多个节点。

### 10.2 完成判定顺序

模型调用 `builtin_node_finish` 时，按以下顺序检查，任一不满足即拒绝完成，节点继续执行：

| 顺序 | 检查 | 不满足时的提示 |
|---|---|---|
| 1 | `finish` 的 `output` 参数非空 | `FINISH_MISSING_OUTPUT` |
| 2 | 没有未结算的写操作（`STARTED` / `UNKNOWN` / `UNKNOWN_PRE_CALL`） | `FINISH_OPEN_EVIDENCE` |
| 3 | 所有 `required=true` 的产出已写入，来源合法 | `FINISH_OUTPUT_*` |
| 4 | 有完成目标 → 该工具在本节点或委派前置节点已完成 | `FINISH_NEED_TARGET` |
| 5 | 无完成目标、没有声明产出、`toolNames` 非空 → 本节点或上游有成功的业务结果即可（空结果也算） | `FINISH_NEED_BUSINESS` |

**"完成"**：证据状态为 `SUCCESS` 且业务未判失败；结果为空也算完成。

配置了 `returnDirect` 的工具成功后，Runtime 以取到的答复作为 `output` 执行同一套判定：通过即完成节点，不经过模型调用 `builtin_node_finish`；未通过则不打断，节点进入下一轮由模型继续。

---

## 11. 平台字段

`platform.<字段>` 取自本轮登录身份（网关注入的请求头）。

| 字段 | 类型 | 含义 |
|---|---|---|
| `userId` | Long | 用户 ID |
| `memberId` | Long | 成员 ID |
| `name` | String | 用户名 |
| `organId` | Long | 机构 ID |
| `organName` | String | 机构名 |
| `organType` | 枚举 | 机构类型 |
| `deptPath` | String | 部门路径 |

只开放上表字段（白名单，配置项 `platform.exposed`）；`passportId`、`clientId`、`sessionType`、`adminUser`、`adminCompany` 及身份上新增的属性默认不开放。

规则：

- `platform.<字段>` 中的字段必须在上表中，否则 Skill 加载失败。
- 平台字段名是保留名：产出的 key、共享值的 key 不能与之同名。
- 参数叶子名与平台字段同名、却没有写 `from: platform.*` 时，加载会记录告警。
- 平台注入的参数不出现在审批文案中。

---

## 12. 内置工具

内置工具始终可用，不需要也不应写入 `toolNames`，不受参数契约、审批、业务判定约束。

| 工具 | 参数 | 作用 |
|---|---|---|
| `builtin_node_follow_up` | `question`、`expectedFields?`、`suggestions?` | 向用户追问，节点挂起（`FOLLOW_UP`），停顿原因由 Runtime 判定。有补查待完成时拒绝（`LOOKUP_PENDING`）。有拒绝待用户决定时为 `DENIED`，不校验也不保存 `expectedFields`，挂起后清除拒绝便签。否则按顺序判定：最近一次业务调用返回多条候选为 `AMBIGUOUS`；带 `expectedFields` 为 `MISSING_INPUT`；其余为 `UNRESOLVED`。只有 `MISSING_INPUT` 的 `expectedFields` 在用户回答后视为来源 `USER`；回答进入历史时带上问题与对应参数；追问得到的值仍只能用于契约允许来自用户的参数；本轮刚回答的问题原样再问时拒绝（`FOLLOW_UP_ANSWERED`） |
| `builtin_node_approval` | `summary` | 请求用户确认被写入闸门拦下的那次写调用，节点挂起（`APPROVAL`）。未先调用写工具时拒绝（`APPROVAL_NOT_GATED`）。只在本节点有被写闸门拦下待确认的写调用时提供给模型 |
| `builtin_node_finish` | `output`、`tables?`（`evidenceId`、`path`、`title`、`columns[]{field,title}`） | 声明完成；有补查待完成时拒绝（`LOOKUP_PENDING`）；通过完成判定（10.2）后节点 `DONE`，写入共享值和实体 |
| `builtin_node_skip` | `reason` | 查询结果表明本节点的写操作不需要执行时调用；只有节点有完成目标、目标工具尚未成功、本节点已有非空的成功读查询时才可调用；有补查待完成时拒绝（`LOOKUP_PENDING`）；调用后节点 `SKIPPED` |
| `builtin_node_fail` | `reason` | 声明失败，节点 `FAILED`；有补查待完成（`LOOKUP_PENDING`）或有拒绝待用户决定（`DECISION_PENDING`，须追问用户）时拒绝 |
| `builtin_node_delegate` | `skillKey`、`objective?` | 委派一个只读技能作为前置节点（见第 15 节）。没有可委派技能或已到委派层级上限时不提供 |
| `builtin_output_set` | `key`、`value`、`sourceType`、`sourceRef`、`sourcePath?` | 写一条产出。`sourceType` 不能是 `MODEL`；来源为 `EVIDENCE` 时 `sourceRef` 填 evidenceId、`sourcePath` 填报文路径，值必须与报文中的值相等。产出无人使用（无节点依赖本节点，且契约产出均非必填、不共享、不沉淀实体）时不提供 |
| `builtin_state_set` | `key`、`value` | 写节点私有便签；不能写保留键 |
| `builtin_evidence_read` | `evidenceId`、`path?`、`offset?`、`limit?`、`keyword?` | 读取本节点或上游节点证据（任意状态）。`path` 用点号与下标，留空为整份；文本按字符分段，数组按 `offset`、`limit` 分页；`keyword` 先定位再按返回的 path 与 offset 读原文。路径不存在、下标越界或 evidenceId 越界时拒绝 |
| `builtin_session_info` | — | 返回会话 ID、节点 ID、节点状态 |
| `builtin_dialogue_search` | `keywords`、`scope?`、`since?`、`until?`、`page?` | 在历史对话中按关键词查找原文。关键词以空格分隔，需全部命中，每个至少两个字。`scope` 为 `CONVERSATION`（缺省，本会话）或 `MINE`（我的全部会话）。`since` / `until` 为 `yyyy-MM-dd`，`until` 含当天。结果只用于理解上下文，业务数据要重新查询。参数不合法时拒绝（`DIALOGUE_SEARCH_INVALID`） |
| `builtin_env_current_datetime` | — | 当前时间 |
| `builtin_env_generate_uuid` | `length?` | 生成 UUID |
| `builtin_env_format_datetime` | `input`、`inputPattern?`、`outputPattern?` | 日期格式化 |
| `builtin_env_add_datetime` | `base`、`amount`、`unit?` | 日期加减 |
| `builtin_env_diff_datetime` | `from`、`to`、`unit?` | 日期间隔 |
| `builtin_env_get_weekday` | `date` | 星期 |
| `builtin_env_random_int` | `min`、`max` | 随机整数 |
| `builtin_env_hash` | `input`、`algorithm?`、`length?` | 哈希 |

---

## 13. 工具调用处理链

业务工具每次调用依次经过以下处理。before 阶段任一环节拒绝，调用即结束，不登记证据。
「顺序」与拦截器 `@Order` 一致，步长 1000，便于中间插入新环节而不改已有编号。

| 顺序 | 环节 | 生效的契约属性 | 拒绝时返回 |
|---|---|---|---|
| 0 | 写范围（WriteScope） | `sideEffect`、节点完成目标 | `WRITE_OUT_OF_SCOPE` |
| 1000 | 参数规范（ArgPolicy） | 工具 schema；`from`/`const` 参数免除 schema 必填检查 | `ARG_JSON_INVALID`、`ARG_REJECTED` |
| 2000 | 参数绑定（ArgBinding） | `from`、`const`、`when` | 不拒绝 |
| 3000 | 参数契约（ParamContract） | `required`、`sources`、`enum`、`missing` | `PARAM_PROVENANCE_*`、`ARG_REJECTED` |
| 4000 | 附加检查（ToolGuard） | 插件实现的前置条件 | `GUARD_DENIED`、`GUARD_UNAVAILABLE` |
| 5000 | 重复调用熔断（Fingerprint） | — | 同工具同参数连续成功调用达到上限（默认 3 次）→ `FINGERPRINT_TRIP`，节点失败 |
| 6000 | 写入闸门（WriteGate） | `sideEffect`、`confirm`、`idempotencyKey` | `APPROVAL_REQUIRED`、`WRITE_IN_FLIGHT`、`WRITE_PENDING_VERIFY` |
| — | 调用工具 | — | 调用异常转为错误码（见 14.4） |
| 7000 | 证据登记（Evidence） | `extracts` | — |
| 8000 | 业务判定（ResponseContract） | `success`、`error` | 业务失败 → `TOOL_BUSINESS_FAILED` 或 `error.code` 的值 |
| — | 熔断计数（Fingerprint after） | — | — |

模型只能看到观测中的文字说明，Runtime 根据错误码决定后续处理（审批、去重、无进展计数）。

### 13.1 扩展点 `CallView`

交给 `ToolGuard` 的只读调用视图字段：

| 字段 | 含义 |
|---|---|
| `skillKey` / `toolName` / `arguments` / `sources` / `pin` | 既有字段，见插件扩展约定 |
| `callId` | 本次调用标识；与证据、拦截记录同源 |
| `calls` | 本节点与上游已成功的工具调用，读写都计入，结果为空也计入；失败、业务失败不计。本节点在前，上游由近到远，同一节点内新的在前。每项 `Call`：工具名、入参（完整入参，来自 `tool_call_record.request`；查不到时为空对象）、副作用、`facts`（该调用结果按抽取项取出的原文：抽取键与值） |
| `operator` | 当前请求用户标识；访客为空 |

---

## 14. 写工具：审批、幂等与核实

### 14.1 审批

| 步骤 | 行为 |
|---|---|
| 1 | 模型调用写工具 → 写入闸门返回 `APPROVAL_REQUIRED` |
| 2 | 模型调用 `builtin_node_approval(summary)` → 待批参数取闸门记下的绑定后参数 → 节点挂起，问题文案 = `summary` + 参数摘要（"标签：值"，敏感参数打码，平台参数不显示） |
| 3 | 用户 `CONFIRM` → 校验参数摘要未变 → 执行该写操作（仍经过完整处理链，跳过审批和熔断）→ 节点继续，模型需自行完成 |
| 3' | 用户 `REJECT` → 不执行该写操作，节点与任务取消，回复说明未执行的操作；`CANCEL` → 任务取消 |
| 4 | 审批挂起超过 `state.reconfirm-after`（默认 24 小时）后，确认不再直接执行，需要重新确认 |

免审批：`confirm: false`，并把工具名加入配置 `state.write-confirm-bypass-tools`。两者缺一不可。

### 14.2 幂等

| 配置 | 幂等键 |
|---|---|
| `idempotencyKey: ["title", "spaceId"]` | 按路径字典序取参数值拼接后取 SHA-256；值缺失的路径跳过 |
| 未配置，或所列参数全部缺失 | 工具名 + 全部参数的摘要 |

同一任务内，"工具名 + 幂等键"相同的写操作：

| 已有证据 | 结果 |
|---|---|
| 业务成功 | 不再调用，直接返回上次结果 |
| 进行中 / 结果不确定 | 拒绝调用 |
| 失败 / 业务失败 / 不存在 | 正常调用 |

建议为每个写工具配置能表达"同一业务动作"的 `idempotencyKey`，例如创建文章用 `spaceId + title`。

选键原则：幂等键要包含所有决定"是不是同一次写入"的参数。同一任务内，键相同的第二次写入不会执行，直接返回上一次的结果，所以凡是"值不同就应该再写一次"的参数都要放进键里。例如修改文章时只用 `id + title` 作键，同一任务内再改这篇文章的正文会被当成重复写入；修改类工具应把会变化的内容字段（如正文）也纳入，或者不配置幂等键（此时用全部参数的摘要）。

### 14.3 核实（VERIFY）

写工具结果不确定时（见 14.4），节点再次打开时处理：

- 配置了 `verify` → 自动回查；
- 未配置 → 挂起 `VERIFY` 断点，由用户确认是否已生效。

结论出来之前，同一写操作不能再次调用，节点不能完成。

### 14.4 调用异常的归类

| 异常 | 读工具 | 写工具 |
|---|---|---|
| 超时 | 失败（`TIMEOUT`） | 不确定（`UNKNOWN`） |
| IO 异常 | 失败 | 不确定 |
| MCP RPC 错误、未知错误 | 失败 | 不确定 |
| 服务不可达 | 失败 | 失败 |
| MCP 工具错误、参数错误 | 失败 | 失败 |

---

## 15. 委派

| 项 | 规则 |
|---|---|
| 可委派技能 | 契约 `delegatable: true`，且 `tools` 中没有写工具；不含发起节点自己的技能 |
| 发起 | 节点内模型调用 `builtin_node_delegate(skillKey, objective)` |
| 深度 | 不超过 `state.delegate-max-depth`（默认 2） |
| 重复 | 同一发起节点下，相同技能、相同目标的前置节点已失败、取消或跳过时，拒绝再次委派 |
| 执行 | 前置节点先执行，发起节点等待；前置节点结束后发起节点继续 |
| 结果 | 前置节点成功 → 发起节点可通过 `evidence.*` 使用其证据，`TOOL succeeded` 条件也认可其证据；前置节点失败 → 发起节点收到一条委派结果说明，由它决定后续处理，任务不会因此失败 |
| 链损坏 | 委派边指向的前置节点缺失时，发起节点 `FAILED`，错误码 `DELEGATE_BROKEN`（`agent_runtime.42238`） |

---

## 16. 装载校验

Skill 每轮加载时先解析 `skill_contract`，再检查根属性 `version`：不通过则本轮直接失败（`CONTRACT_VERSION_INVALID` / `OUTDATED` / `AHEAD`），不跳过该技能。通过后再校验契约；任一装载规则不满足，该 Skill 被丢弃（只记录错误日志）；数字员工没有任何可用 Skill 时，规划失败。续跑任务时，图中引用的技能有任何一个未装载成功，本轮失败（`SKILL_UNAVAILABLE`），任务保持原状；技能服务不可用时本轮失败（`DEPENDENCY_UNAVAILABLE`）。技能的动作语义来源暂时不可用（`SpecUnavailableException`）时，本轮失败（`DEPENDENCY_UNAVAILABLE`），新建和续跑任务都一样；来源配置错误时该技能被丢弃。

| # | 规则 |
|---|---|
| 0 | 根属性 `version` 被当前 Runtime 接受（见 [2.1](#21-契约格式版本)） |
| 1 | `skill_contract` 非空，且是合法 JSON |
| 2 | 所有 `args.*.from` 的前缀合法 |
| 3 | 配置了 `target` 时，它是 `tools` 中的 `WRITE` 工具 |
| 4 | `delegatable=true` 时，`tools` 中没有 `WRITE` 工具 |
| 5 | `tools` 的 key 非空 |
| 6 | （已取消） |
| 7 | `confirm: true` 只出现在 `WRITE` 工具上 |
| 8 | `verify.tool` 非空、在 `contract.tools` 中、且为 `NONE` |
| 9 | 同一参数不能同时有 `from` 和 `const` |
| 10 | `platform.<字段>` 的字段是开放的平台字段 |
| 11 | 每个 `extracts[].path` 非空 |
| 12 | `type: LIST` 的产出配置了非空 `fields` |
| 13 | 枚举属性的取值合法（区分大小写） |
| 14 | `returnDirect` 只出现在 `NONE` 工具上 |

以下内容**不在装载时校验**，由编写者保证：

- `target`、`missing.tool`、`verify.tool` 是否在 `toolNames` 中（`target` 不在时运行时视为未配置）；
- `idempotencyKey`、`verify.args` 引用的参数是否存在；
- `success.op` 是否配置；
- 必填参数是否有可满足的来源；
- `inputs.provider` 是否存在（规划时检查，不存在则规划失败）。

---

## 17. 错误码

以下错误码出现在工具观测中，供模型和日志使用。

| 错误码 | 名称 | 含义 |
|---|---|---|
| `agent_runtime.40003` | `MCP_TOOL_ERROR` | MCP 工具返回错误 |
| `agent_runtime.40004` | `TOOL_BUSINESS_FAILED` | 业务失败（未配置 `error.code` 时） |
| `agent_runtime.40014` | `MCP_INVALID_PARAMS` | MCP 参数错误 |
| `agent_runtime.40015` | `MCP_RPC_ERROR` | MCP RPC 错误 |
| `agent_runtime.40016` | `TOOL_TIMEOUT` | 工具超时 |
| `agent_runtime.40017` | `TOOL_UNREACHABLE` | 工具不可达 |
| `agent_runtime.40018` | `TOOL_IO_ERROR` | 工具 IO 异常 |
| `agent_runtime.40029` | `TOOL_ERROR` | 工具未知错误 |
| `agent_runtime.40020` | `ARG_JSON_INVALID` | 参数不是合法 JSON |
| `agent_runtime.40032` | `ARG_REJECTED` | 参数不是对象、缺少 schema 必填项，或枚举值不合法 |
| `agent_runtime.40022` | `PARAM_PROVENANCE_FAIL` | 必填参数缺失且配置为失败 |
| `agent_runtime.40023` | `PARAM_PROVENANCE_CALL_TOOL` | 须先调用补数工具 |
| `agent_runtime.40024` | `PARAM_PROVENANCE_ASK_USER` | 须向用户追问 |
| `agent_runtime.40025` | `PARAM_PROVENANCE_REJECTED` | 参数来源不可信 |
| `agent_runtime.40026` | `FINGERPRINT_TRIP` | 重复调用熔断 |
| `agent_runtime.40027` | `CATALOG_DENIED` | 工具不在本节点可调用范围 |
| `agent_runtime.40028` | `STATE_KEY_RESERVED` | 写入了保留便签键 |
| `agent_runtime.40030` | `WRITE_PENDING_VERIFY` | 写操作结果待确认 |
| `agent_runtime.40031` | `WRITE_IN_FLIGHT` | 写操作进行中 |
| `agent_runtime.42221` | `APPROVAL_REQUIRED` | 写操作须先经用户确认 |
| `agent_runtime.42206` | `WRITE_CONTRACT_INCOMPLETE` | 审批的工具不是本契约的写工具 |
| `agent_runtime.42223` | `SOURCE_REJECT` | 产出来源校验失败 |
| `agent_runtime.42236` | `PLATFORM_FIELD_FORBIDDEN` | 使用了平台保留字段名 |
| `agent_runtime.42243` | `OUTPUT_PATH_INVALID` | 产出键为空 |
| `agent_runtime.42244` | `OUTPUT_WRITE_FORBIDDEN` | 产出键未声明 |
| `agent_runtime.42245` | `APPROVAL_NOT_GATED` | 申请确认前没有被写入闸门拦下的写调用 |
| `agent_runtime.42247` | `FOLLOW_UP_ANSWERED` | 本轮刚回答的追问被原样再问（问题与待补参数都相同） |
| `agent_runtime.42235` | `EVIDENCE_PATH_INVALID` | 证据 ID 为空 |
| `agent_runtime.40411` | `SKILL_NOT_FOUND` | 委派的技能不存在 |
| `agent_runtime.42237` | `DELEGATE_FORBIDDEN` | 禁止委派 |
| `agent_runtime.42238` | `DELEGATE_BROKEN` | 委派链损坏：前置节点缺失 |
| `agent_runtime.42239` | `DELEGATE_REPEATED` | 重复委派 |
| `agent_runtime.42212` | `PROVIDER_UNAVAILABLE` | `inputs.provider` 不可用（规划失败） |
| `agent_runtime.42252` | `GUARD_DENIED` | 调用被前置条件拦下 |
| `agent_runtime.42254` | `DECISION_PENDING` | 有拒绝待用户决定：不能失败，也不能执行其他写操作 |
| `agent_runtime.42255` | `LOOKUP_PENDING` | 有补查待完成：不能追问、失败、完成或跳过 |
| `agent_runtime.42256` | `NODE_ROUNDS_EXHAUSTED` | 节点处理轮次已用完 |
| `agent_runtime.42257` | `NODE_STALLED` | 节点连续多轮没有进展 |
| `agent_runtime.42258` | `NODE_DECLARED_FAILED` | 模型声明节点失败 |
| `agent_runtime.42259` | `SKILL_UNAVAILABLE` | 续跑时图中引用的技能未装载成功 |
| `agent_runtime.42261` | `CONTRACT_VERSION_INVALID` | 执行契约缺少有效的格式版本号 |
| `agent_runtime.42262` | `CONTRACT_VERSION_OUTDATED` | 执行契约格式版本已过时，须升级契约 |
| `agent_runtime.42263` | `CONTRACT_VERSION_AHEAD` | 执行契约格式版本高于当前 Runtime，须升级运行时 |
| `agent_runtime.50003` | `DEPENDENCY_UNAVAILABLE` | 依赖不可用（含技能服务） |
| `agent_runtime.50012` | `GUARD_UNAVAILABLE` | 调用前检查不可用 |

---

## 18. 枚举汇总

| 枚举 | 取值 |
|---|---|
| `mode` | `REACT`、`PLAN` |
| `sideEffect` | `NONE`、`WRITE` |
| `args.*.when` | `ALWAYS`、`UNIQUE` |
| `args.*.sources`、`outputs.*.sources` | `USER`、`EVIDENCE`、`NODE_OUTPUT`、`SHARED`、`SESSION`、`PRIOR_TASK`、`MODEL`、`CONTRACT`、`PLATFORM` |
| `args.*.missing.action` | `ASK_USER`、`CALL_TOOL`、`FAIL` |
| `success.op` | `EQ`、`NE`、`IN`、`NOT_IN`、`TRUTHY`、`EXISTS` |
| `outputs.*.type` | `VALUE`、`LIST` |
| `outputs.*.share` | `TASK`、`SESSION` |
| `from` 前缀 | `inputs.`、`outputs.`、`shared.`、`session.`、`prior.`、`platform.`、`evidence.`（`call.` 仅限 `verify.args`） |

所有枚举值区分大小写。

---

## 19. 解析规则与未生效属性

**解析规则**

| 规则 | 说明 |
|---|---|
| 未知属性 | 忽略，不报错 |
| 注释 | 允许 `//`、`/* */` |
| 空字符串 | 视为未配置 |
| 枚举 | 区分大小写；非法值导致 Skill 加载失败 |
| 常量键名 | 参数常量是 `args.*.const`，产出常量是 `outputs.*.constant` |

**当前未生效的属性**（可以配置，但不影响行为）

| 属性 | 状态 |
|---|---|
| `outputs.*.minItems`、`outputs.*.hint`、`outputs.*.fields` | 只投影进提示词，不参与校验（`LIST` 的 `fields` 非空校验除外） |
| `inputs.*.required` | 只在提示词中标记缺失，不阻止执行 |
