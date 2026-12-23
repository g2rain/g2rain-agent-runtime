# Skill 编写指南

本指南说明如何为一个业务系统编写一套可以直接加载运行的数字员工与 Skill 配置。它既供开发人员使用，也可以直接交给 Codex、Claude Code 等编码代理执行：按第 1 节准备输入，按第 3 节的步骤生成，最后用第 7 节的清单自检。

契约属性的完整定义见 [CONTRACT_SPEC.md](CONTRACT_SPEC.md)；`semantic_desc`、`skill_manual`、数字员工画像都是发给模型的文字，同时遵守 [PROMPT_GUIDE.md](PROMPT_GUIDE.md) 第 4 节的写法。本指南中的规则以这两份规范为依据；技能的描述与手册另参照 Agent Skills 规范（agentskills.io）与 Anthropic《Skill authoring best practices》。

---

## 目录

1. [输入与产出](#1-输入与产出)
2. [给编码代理的任务说明](#2-给编码代理的任务说明)
3. [编写步骤](#3-编写步骤)
4. [编写规则](#4-编写规则)
5. [契约片段模板](#5-契约片段模板)
6. [完整示例](#6-完整示例)
7. [自检清单](#7-自检清单)
8. [常见错误](#8-常见错误)
9. [能力工具](#9-能力工具)

---

## 1. 输入与产出

### 1.1 需要准备的输入

| 输入 | 内容 | 用途 |
|---|---|---|
| 业务域说明 | 系统管理哪些业务对象、对象之间的关系、哪些操作是高影响操作 | 划分 Skill、写数字员工画像、写业务规则 |
| MCP 工具清单 | 每个工具的 `name`、`description`、`inputSchema`（参数名、类型、必填） | 写契约 `tools` 与 `tools.<t>.args` |
| 响应格式 | 统一响应包装的结构，例如 `{status, errorCode, errorMessage, data}`；列表、分页、详情各自的 `data` 结构 | 写 `success`、`error`、`extracts` |
| 机构 | `organ_id`、资源类型（`PLATFORM` 平台级 / `CUSTOM` 租户级） | 写 SQL |

g2rain 服务的统一响应包装为：

```json
{"status": 200, "errorCode": null, "errorMessage": null, "data": ...}
```

### 1.2 产出物

一份 SQL 脚本，向 agent-studio 的两张表插入数据：

| 表 | 每行代表 |
|---|---|
| `agent_profile` | 一个数字员工 |
| `skill_profile` | 一个技能，属于一个数字员工（`agent_id`），包含 `semantic_desc`、`skill_manual`、`skill_contract` |

技能可调用的业务工具就是契约 `tools` 的键（下文称 `toolNames`），不另建绑定。

### 1.3 运行时在哪个阶段读到哪段文字

数字员工与技能的文字按「先目录、选中后再看全文」的方式进入模型，与 Agent Skills 规范的渐进加载一致。写之前先弄清每段文字在哪里被读到：

| 阶段 | 读到的内容 | 用来做什么 |
|---|---|---|
| 意图判定 | 所有候选数字员工的 `mission_desc`（为空用 `identity_desc`）；这些员工全部技能的 `skill_name` 与 `semantic_desc` | 判断本轮如何推进、交给哪个数字员工 |
| 候选筛选 | 选中员工全部技能的 `semantic_desc` | 挑出完成目标所需的技能；只用通用能力就能完成时不选 |
| 规划 | 选中员工的画像五段；候选技能的 `skill_manual` 与写工具 | 拆节点、定依赖、定完成目标 |
| 节点执行 | 画像五段；本节点技能的 `skill_manual`；工具目录；可委派技能的目录 | 调用工具完成节点目标 |

所以：`mission_desc` 与 `semantic_desc` 相当于目录，每轮都会和其他员工、其他技能的描述并列出现，决定会不会被选中；画像五段与 `skill_manual` 是选中之后才读的全文，决定执行得对不对。

---

## 2. 给编码代理的任务说明

把下面这段与第 1 节的输入一起交给编码代理即可：

```text
请按 docs/SKILL_GUIDE.md 为以下业务系统编写数字员工与 Skill 配置，产出一份可执行的 SQL 脚本。

要求：
1. 严格遵循 docs/CONTRACT_SPEC.md 中的属性定义、docs/SKILL_GUIDE.md 第 3、4 节的写法与规则。
2. 每个 skill_contract 必须是合法 JSON，不写注释。
3. 每个工具的 args 只包含该工具 inputSchema 中真实存在、且需要约束来源的参数。
4. 完成后按第 7 节"自检清单"逐项检查，并在 SQL 末尾以注释列出检查结果。

业务域说明：<粘贴>
MCP 工具清单：<粘贴>
响应格式：<粘贴>
organ_id：<填写>，resource_type：<PLATFORM 或 CUSTOM>
```

---

## 3. 编写步骤

### 步骤 1：划分 Skill

| 原则 | 说明 |
|---|---|
| 按业务对象和生命周期划分 | 例如"文章生命周期""标签管理""站点与栏目"，不要一个接口一个 Skill |
| 大小适中 | 每个 Skill 一般包含 3～15 个工具 |
| 前置查询可以共享 | 一个 Skill 需要先定位其他对象（例如打标签前要找到文章）时，把对应的只读查询工具也加入该 Skill 的 `toolNames` |
| 纯查询能力可以委派 | 只包含只读工具、会被其他 Skill 复用的查询能力，可以单独成为 `delegatable: true` 的 Skill |

### 步骤 2：写数字员工画像（agent_profile）

| 字段 | 写法 |
|---|---|
| `identity_desc` | 一句话：是谁、负责什么领域 |
| `mission_desc` | 意图判定时代表这个数字员工，写法同 `semantic_desc`：负责什么、用户说什么时选它、不负责什么。要具体，因为它要和其他员工的描述并列比较 |
| `boundary_desc` | 不处理什么；不承诺系统不具备的能力 |
| `style_desc` | 语气与表达要求 |
| `principle_desc` | 本员工特有的行为原则；平台通用的原则（如不编造结果）不必再写 |

### 步骤 3：写 semantic_desc

`semantic_desc` 是技能的目录条目。模型只凭它判断本轮要不要用这个技能，所以它决定技能会不会被选中、会不会被误选。

格式：**负责……。适用于……时。不负责……（由某技能负责）。**

| 规则 | 理由 |
|---|---|
| 用第三人称，以「负责」开头，不写「我」「你」 | 描述与其他技能并列放进提示词，人称不一致会干扰选择 |
| 「适用于」写用户会怎么说：列出常见的动作与对象说法（查询、新建、修改、停用、删除……） | 模型按用户原话匹配描述，说法覆盖越全，选得越准 |
| 「不负责」写与相邻技能的分界，并写明由哪个技能负责（用 `skill_name`） | 同一员工的技能常常管相邻的对象，误选多发生在分界处 |
| 200 字以内（字段上限 1000 字） | 意图判定与候选筛选每轮都带上全部技能的描述 |
| 不写操作步骤、默认值、工具名 | 这些属于手册；描述只回答「该不该选我」 |
| 不含尖括号和标签 | 描述会放进提示词的标签里，尖括号会破坏结构 |

示例（中性占位）：

> 好：负责示例系统的记录与记录分类。适用于查询、新建、修改、停用、删除记录或记录分类时。不负责记录的标签（由「标签管理」负责）。
>
> 差：记录相关功能。（没写何时用，也没写分界）

### 步骤 4：写 skill_manual

`skill_manual` 是技能被选中后才读的全文，在规划与节点执行时注入。它只写模型不知道、且平台没有负责的业务知识。

**平台已经负责、手册不再写的事项**（写在执行提示词与工具说明里，所有技能通用）：

- 不编造数据、主键和结果，以工具实际返回为准。
- 缺少业务主键时用查询工具获取，不向用户要 ID；平台注入的参数（如 `organId`）不向用户要，也不自己填。
- 写操作是否需要用户确认由平台拦截判定，拦下后按提示调用 `builtin_node_approval`。
- 只有用户能提供的信息缺失时，用 `builtin_node_follow_up` 追问。
- 查询结果为空时如实说明。
- 目标完成用 `builtin_node_finish`；写操作无法完成用 `builtin_node_fail` 说明原因，不为满足结束条件补调查询。
- 给用户的文字不出现内部主键。

这些规则在手册里重复写，措辞稍有出入就会与平台规则冲突，所以不写。某个业务确实需要不同于通用规则的做法时（例如查询为空时允许直接创建），在手册里明确写出：手册的业务规则优先于平台的通用规则。

使用固定结构：

```markdown
## 目标
一两句话说明本技能完成什么。

## 业务规则
- 定位：本业务对象用什么定位（名称、编码、上游结果），找不到时怎么办。
- 查询结果：给用户看哪些字段、用列表还是表格、要不要写数量；不写时每次展示的样子都可能不同。
- 默认值：用户未说明时采用的取值，写明具体值。
- 高影响操作：哪些操作只有用户本轮明确要求才做（如发布、删除）。
- 顺序：必须先完成的前置步骤；顺序固定、容易出错的流程写成编号步骤。
- 边界：不处理的事项，由哪个技能处理。

## 前置与产出
- 需要的输入。
- 完成后应产生的业务结果（ID、状态）。

## 示例（可选）
- 容易误解的说法与正确处理，一两条即可。
```

写法：

| 规则 | 理由 |
|---|---|
| 每条业务规则后附一句理由 | 模型能据此处理规则没写到的情况 |
| 语气平实；「必须」「不得」只用于违反后业务会出错的规则 | 语气过重会让模型在不相干的场合过度执行 |
| 术语与业务系统一致，一个对象全文只用一个名字 | 名字不一致，模型会当成两个对象 |
| 工具名写注册名原文 | 模型按名字调用工具 |
| 不写会过期的内容（具体日期、「今年」） | 手册长期使用 |
| 2000 字以内 | 规划时所有候选技能的手册一起注入；节点执行时每一轮都带本技能手册 |

### 步骤 5：写 skill_contract

按以下顺序编写：

| 顺序 | 内容 | 依据 |
|---|---|---|
| 1 | 为技能要用的每个业务工具建立 `tools.<t>`（这些键就是 `toolNames`），确定 `sideEffect`、`label` | 工具语义 |
| 2 | 为每个工具写 `success`、`error` | 响应格式 |
| 3 | 为查询工具写 `extracts`（`key` 全局唯一、`path` 指向数据、需要时加 `entity`） | 响应中的 `data` 结构 |
| 4 | 为需要约束来源的参数写 `args` | 第 4.3 节 |
| 5 | 为写工具写 `idempotencyKey`，需要时写 `verify` | 第 4.4 节 |
| 6 | 需要向下游或后续任务传值时，写 `outputs`（含 `share`）和对应的 `inputs` | 第 4.5 节 |
| 7 | 只做一种写操作时写 `target` | 第 4.6 节 |
| 8 | 确定 `mode`、`delegatable` | 第 4.1 节 |

### 步骤 6：生成 SQL

按 [第 6.3 节](#63-sql) 的格式生成两张表的插入语句，ID 自行规划不冲突的区间。

### 步骤 7：用 eval 验证

每个技能至少准备三条测评用例：一条应当选中并正确完成，一条说法相近但应当交给相邻技能，一条覆盖写操作或最容易出错的业务规则。改描述或手册后，在实际使用的模型上前后各跑一次对比。

---

## 4. 编写规则

规则分为三级：**必须**（违反会导致加载失败或运行出错）、**应当**（违反会导致行为不符合预期）、**禁止**。

### 4.1 根属性

| # | 级别 | 规则 |
|---|---|---|
| R1 | 必须 | `skill_contract` 是合法 JSON；枚举值使用规范中的大写写法 |
| R2 | 应当 | `mode` 使用 `REACT` |
| R3 | 必须 | `delegatable: true` 的 Skill 中不能有 `WRITE` 工具 |
| R4 | 应当 | `toolNames` 中的每个业务工具都在 `tools` 中配置 |
| R5 | 禁止 | 把内置工具（`builtin_*`）写进 `toolNames` 或 `tools` |

### 4.2 工具

| # | 级别 | 规则 |
|---|---|---|
| T1 | 必须 | 有副作用的工具（新增、修改、删除、状态变更）设为 `"sideEffect": "WRITE"`；查询设为 `"NONE"` |
| T2 | 必须 | `WRITE` 工具配置 `success` |
| T3 | 应当 | 每个工具都配置 `success` 和 `error`，否则 Runtime 不做业务判定 |
| T4 | 应当 | 每个工具都配置 `label`，用作给用户的过程提示，写成动作短语，如"查询标签列表" |
| T5 | 禁止 | 在 `NONE` 工具上写 `"confirm": true` |
| T6 | 应当 | 查询工具配置 `extracts`，`key` 在整个 Skill 内唯一 |

### 4.3 参数

| # | 级别 | 规则 |
|---|---|---|
| A1 | 必须 | `args` 只写该工具 inputSchema 中真实存在的参数。**不要把技能内所有参数复制到每个工具上** |
| A2 | 必须 | 机构、用户等身份参数使用 `from: "platform.<字段>"`，并配 `missing: {"action": "FAIL", "message": "..."}` |
| A3 | 必须 | 选填的参数（如查询过滤条件）写 `"required": false`，或者不列入 `args`。`required` 默认为 `true` |
| A4 | 应当 | **只针对写工具**：业务主键（ID）参数写 `"sources": ["EVIDENCE"]` 或 `["USER", "EVIDENCE"]`，防止模型编造 ID。查询工具不需要写 `sources` |
| A5 | 应当 | 可以由模型根据用户意图自由填写的参数（标题、正文、名称等），**不列入 `args`**，或写 `"sources": ["USER", "MODEL"]` |
| A6 | 必须 | `missing` 只写在必填参数上；`missing.action = CALL_TOOL` 时，`tool` 必须在 `toolNames` 中，并且**不能是参数所属的工具本身** |
| A7 | 禁止 | `from` 与 `const` 同时出现 |
| A8 | 禁止 | **只针对写工具**：`from` + `sources: ["USER", ...]` 但不含 `MODEL`。绑定失败时，用户回答也会被判定为模型编造，导致反复追问。需要回退时写 `from` + `"sources": ["MODEL"]`。查询工具不需要写 `sources` |
| A9 | 应当 | **只针对写工具**：数组中的 ID 用 `[]` 路径逐项校验，例如 `"tagIds[]": {"sources": ["EVIDENCE"]}`。查询工具不需要写 `sources` |
| A10 | 应当 | 敏感参数（证件号、手机号等）写 `"sensitive": true` |
| A11 | 应当 | 会出现在审批文案中的参数写 `label`，例如 `"label": "文章标题"` |
| A12 | 禁止 | 在 `args.*.from` 中使用 `prior.`（键需要具体实体 ID，编写时无法确定）；需要前情时使用 `inputs.*.from: "prior.<type>"` |
| A13 | 禁止 | 使用 `from: "shared.*"` / `"session.*"` 却没有任何 Skill 通过 `outputs.*.share` 写入该键 |

### 4.4 写工具

| # | 级别 | 规则 |
|---|---|---|
| W1 | 应当 | 配置 `idempotencyKey`，由能表达"同一业务动作"的参数组成。例如：创建文章 `["spaceId", "title"]`，打标签 `["articleId"]`，删除 `["id"]` |
| W2 | 应当 | 能回查结果的写工具配置 `verify`：回查工具必须是同一 Skill 中的 `NONE` 工具，参数用 `from: "call.<参数>"` 引用原请求；回查工具的 `success` 必须能在"查不到"时判为失败 |
| W3 | 应当 | 不需要写 `"confirm": true`（`WRITE` 默认需要确认）。确需免确认的，写 `"confirm": false` 并在部署配置 `state.write-confirm-bypass-tools` 中加入工具名 |

### 4.5 输入、产出与共享

| # | 级别 | 规则 |
|---|---|---|
| O1 | 应当 | 只有需要传给下游节点或后续任务的值才声明为 `outputs` |
| O2 | 必须 | 声明的产出若不是每次都会写入，写 `"required": false`（默认 `true`，未写入时节点无法完成） |
| O3 | 必须 | 产出的 key 不能与平台字段同名：`userId`、`memberId`、`name`、`organId`、`organName`、`organType`、`deptPath` |
| O4 | 应当 | 跨技能传值使用 `outputs.<k>.share`（`TASK` 或 `SESSION`），接收方用 `inputs.<k>.from: "shared.<k>"` 或 `"session.<k>"` |
| O5 | 应当 | `outputs.<k>.sources` 写 `["EVIDENCE"]` 或 `["EVIDENCE", "USER"]`，保证产出来自真实结果 |
| O6 | 应当 | 业务对象需要在后续任务中引用时，在查询工具的 `extracts` 上配置 `entity: {"type": "...", "id": "id", "name": "<名称字段>"}`；保存工具只回主键时配置 `entity: {"type": "...", "scalar": "id", "name": "<入参名称字段>"}` |

### 4.6 完成目标

节点完成目标由规划按本轮目标指定，契约 `target` 只是默认值，判定规则见契约规范第 10 节。

| # | 级别 | 规则 |
|---|---|---|
| D1 | 必须 | 写工具在 `tools` 中声明 `"sideEffect": "WRITE"`，规划只会从这些工具中选择完成目标 |
| D2 | 应当 | 只做一种写操作的 Skill 配置 `target`（该写工具名），单候选直接出图时也有完成目标 |
| D3 | 应当 | 承担多种写操作（新增、修改、删除等）的 Skill 不配 `target`，由规划按节点指定 |
| D4 | 必须 | `target` 必须是本 Skill 的 `WRITE` 工具，否则 Skill 加载失败 |

---

## 5. 契约片段模板

以下模板基于 g2rain 的响应包装 `{status, errorCode, errorMessage, data}`。

### 5.1 通用的成功与错误

```json
"success": {"path": "status", "op": "EQ", "value": 200},
"error": {"code": "errorCode", "message": "errorMessage"}
```

### 5.2 查询列表

```json
"get_tag_list": {
  "label": "查询标签列表",
  "sideEffect": "NONE",
  "args": {
    "organId": {
      "from": "platform.organId",
      "missing": {"action": "FAIL", "message": "缺少机构上下文"}
    },
    "tagName": {"required": false, "sources": ["USER", "MODEL"]}
  },
  "success": {"path": "status", "op": "EQ", "value": 200},
  "error": {"code": "errorCode", "message": "errorMessage"},
  "extracts": [
    {"key": "tag_list", "path": "data", "fields": ["id", "tagName"],
     "entity": {"type": "tag", "id": "id", "name": "tagName"}}
  ]
}
```

### 5.3 查询分页

```json
"extracts": [
  {"key": "article_page", "path": "data.records", "fields": ["id", "title", "status"]}
]
```

### 5.4 创建

```json
"post_tag_save": {
  "label": "创建标签",
  "sideEffect": "WRITE",
  "idempotencyKey": ["tagName"],
  "args": {
    "organId": {
      "from": "platform.organId",
      "missing": {"action": "FAIL", "message": "缺少机构上下文"}
    },
    "tagName": {"sources": ["USER", "MODEL"], "label": "标签名称"}
  },
  "success": {"path": "status", "op": "EQ", "value": 200},
  "error": {"code": "errorCode", "message": "errorMessage"},
  "extracts": [{"key": "tag_saved", "path": "data",
                  "entity": {"type": "tag", "scalar": "id", "name": "tagName"}}]
}
```

### 5.5 按 ID 操作（修改状态、删除）

```json
"delete_tag_id": {
  "label": "删除标签",
  "sideEffect": "WRITE",
  "idempotencyKey": ["id"],
  "args": {
    "id": {
      "sources": ["EVIDENCE"],
      "missing": {"action": "CALL_TOOL", "tool": "get_tag_list"},
      "label": "标签 ID"
    }
  },
  "success": {"path": "status", "op": "EQ", "value": 200},
  "error": {"code": "errorCode", "message": "errorMessage"}
}
```

### 5.6 写操作回查

```json
"post_article_save": {
  "sideEffect": "WRITE",
  "idempotencyKey": ["spaceId", "title"],
  "verify": {
    "tool": "get_article_list",
    "args": {
      "spaceId": {"from": "call.spaceId"},
      "title": {"from": "call.title"}
    }
  }
}
```

回查工具 `get_article_list` 的 `success` 需要在查不到时判为失败，例如：

```json
"success": {"path": "data", "op": "TRUTHY"}
```

（`TRUTHY` 对空数组判为 false。）

### 5.7 跨技能传值

提供方 Skill：

```json
"outputs": {
  "spaceId": {
    "type": "VALUE",
    "required": false,
    "share": "TASK",
    "sources": ["EVIDENCE"],
    "hint": "目标内容空间 ID"
  }
}
```

使用方 Skill：

```json
"inputs": {
  "spaceId": {"from": "shared.spaceId", "required": false, "provider": "cms.structure.manage"}
},
"tools": {
  "post_article_save": {
    "args": {
      "spaceId": {"from": "inputs.spaceId", "sources": ["MODEL"], "label": "内容空间"}
    }
  }
}
```

`inputs.spaceId` 取到值时参数被自动绑定；取不到时允许模型填写（例如模型先查询空间得到 ID）。

---

## 6. 完整示例

以 CMS 的"标签与文章打标"为例。

### 6.1 工具

| 工具 | 类型 | 参数 | 说明 |
|---|---|---|---|
| `get_tag_list` | 查询 | `organId`、`tagName?` | 标签列表 |
| `post_tag_save` | 写 | `organId`、`tagName` | 创建标签 |
| `delete_tag_id` | 写 | `id` | 删除标签 |
| `get_article_list` | 查询 | `organId`、`title?`、`spaceId?` | 文章列表（用于定位要打标的文章） |
| `post_article_tag_relation_batch_add_tags` | 写 | `articleId`、`tagIds[]` | 为文章批量添加标签 |
| `get_article_tag_relation_list` | 查询 | `articleId?`、`tagId?` | 文章标签关系 |
| `delete_article_tag_relation_id` | 写 | `id` | 解除一条文章标签关系 |

### 6.2 skill_contract

```json
{
  "mode": "REACT",
  "delegatable": false,
  "tools": {
    "get_tag_list": {
      "label": "查询标签",
      "sideEffect": "NONE",
      "args": {
        "organId": {"from": "platform.organId", "missing": {"action": "FAIL", "message": "缺少机构上下文"}},
        "tagName": {"required": false, "sources": ["USER", "MODEL"]}
      },
      "success": {"path": "status", "op": "EQ", "value": 200},
      "error": {"code": "errorCode", "message": "errorMessage"},
      "extracts": [
        {"key": "tag_list", "path": "data", "fields": ["id", "tagName"],
         "entity": {"type": "tag", "id": "id", "name": "tagName"}}
      ]
    },
    "post_tag_save": {
      "label": "创建标签",
      "sideEffect": "WRITE",
      "idempotencyKey": ["tagName"],
      "args": {
        "organId": {"from": "platform.organId", "missing": {"action": "FAIL", "message": "缺少机构上下文"}},
        "tagName": {"sources": ["USER", "MODEL"], "label": "标签名称"}
      },
      "success": {"path": "status", "op": "EQ", "value": 200},
      "error": {"code": "errorCode", "message": "errorMessage"},
      "extracts": [{"key": "tag_saved", "path": "data",
                  "entity": {"type": "tag", "scalar": "id", "name": "tagName"}}]
    },
    "delete_tag_id": {
      "label": "删除标签",
      "sideEffect": "WRITE",
      "idempotencyKey": ["id"],
      "args": {
        "id": {"sources": ["EVIDENCE"], "missing": {"action": "CALL_TOOL", "tool": "get_tag_list"}, "label": "标签 ID"}
      },
      "success": {"path": "status", "op": "EQ", "value": 200},
      "error": {"code": "errorCode", "message": "errorMessage"}
    },
    "get_article_list": {
      "label": "查找文章",
      "sideEffect": "NONE",
      "args": {
        "organId": {"from": "platform.organId", "missing": {"action": "FAIL", "message": "缺少机构上下文"}},
        "title": {"required": false, "sources": ["USER", "MODEL"]}
      },
      "success": {"path": "status", "op": "EQ", "value": 200},
      "error": {"code": "errorCode", "message": "errorMessage"},
      "extracts": [
        {"key": "article_list", "path": "data", "fields": ["id", "title", "status"],
         "entity": {"type": "article", "id": "id", "name": "title"}}
      ]
    },
    "post_article_tag_relation_batch_add_tags": {
      "label": "为文章添加标签",
      "sideEffect": "WRITE",
      "idempotencyKey": ["articleId", "tagIds"],
      "args": {
        "articleId": {"sources": ["USER", "EVIDENCE"], "missing": {"action": "CALL_TOOL", "tool": "get_article_list"}, "label": "文章 ID"},
        "tagIds[]": {"sources": ["EVIDENCE"], "label": "标签 ID"}
      },
      "success": {"path": "status", "op": "EQ", "value": 200},
      "error": {"code": "errorCode", "message": "errorMessage"},
      "extracts": [{"key": "article_tags_added", "path": "data"}]
    },
    "get_article_tag_relation_list": {
      "label": "查询文章标签",
      "sideEffect": "NONE",
      "args": {
        "articleId": {"required": false, "sources": ["USER", "EVIDENCE"]},
        "tagId": {"required": false, "sources": ["USER", "EVIDENCE"]}
      },
      "success": {"path": "status", "op": "EQ", "value": 200},
      "error": {"code": "errorCode", "message": "errorMessage"},
      "extracts": [{"key": "article_tag_relation_list", "path": "data", "fields": ["id", "articleId", "tagId"]}]
    },
    "delete_article_tag_relation_id": {
      "label": "解除文章标签",
      "sideEffect": "WRITE",
      "idempotencyKey": ["id"],
      "args": {
        "id": {"sources": ["EVIDENCE"], "missing": {"action": "CALL_TOOL", "tool": "get_article_tag_relation_list"}, "label": "关系 ID"}
      },
      "success": {"path": "status", "op": "EQ", "value": 200},
      "error": {"code": "errorCode", "message": "errorMessage"}
    }
  }
}
```

要点说明：

| 位置 | 说明 |
|---|---|
| `organId` | 由平台注入，模型不能修改；缺失时节点直接失败 |
| `tagName`（查询） | 选填过滤条件，`required: false` |
| `tagName`（创建） | 名称由用户提出、模型填写，所以允许 `USER`、`MODEL` |
| `delete_tag_id.id` | 只接受查询结果中的 ID；缺失时要求先调用 `get_tag_list` |
| `articleId` | 用户直接给出的 ID，或文章查询结果中的 ID；缺失时先查文章 |
| `tagIds[]` | 每个标签 ID 都必须来自查询或创建结果 |
| 不配 `target` | 承担多种写操作，由规划按节点指定完成目标；纯查询节点拿到结果（含为空）即可完成 |

### 6.3 SQL

```sql
INSERT INTO `skill_profile`
(`id`, `organ_id`, `agent_id`, `skill_key`, `skill_name`, `resource_type`, `semantic_desc`, `skill_manual`, `skill_contract`,
 `status`, `description`, `version`, `delete_flag`)
VALUES
(11004, 2, 10001, 'cms.tagging.manage', '标签与文章打标', 'PLATFORM',
 '负责 CMS 标签库及文章与标签的关系。适用于查询、创建、删除标签，以及给文章打标、查看或解除文章标签时。不负责文章正文、发布状态（由「文章内容生命周期」负责）或网站导航（由「站点与信息架构管理」负责）。',
 '## 目标
维护 CMS 标签，并管理文章与标签之间的关系。

## 业务规则
- 定位文章：按标题用 get_article_list 查找；上游步骤或前情已有文章时直接使用，避免重复查询。
- 标签名用用户原文，因为标签会直接展示在站点上。
- 打标时目标标签不存在且用户要求使用：先创建标签，再打标。
- 删除标签、解除标签关系只在用户本轮明确要求时执行，因为会影响已发布文章的展示。
- 不修改文章正文、发布状态或网站导航。

## 前置与产出
- 打标需要已定位的文章和标签。
- 完成后产生标签 ID 或文章标签关系。',
 '<上一节的 JSON，压缩为一行>',
 'ACTIVE', 'CMS 标签打标能力', 0, 0);
```

---

## 7. 自检清单

逐项检查，全部通过后再提交。

**描述与手册**

- [ ] `semantic_desc` 按「负责……。适用于……时。不负责……」写，第三人称，200 字以内，不含工具名和尖括号
- [ ] 「不负责」写明了由哪个技能负责
- [ ] `mission_desc` 写清了负责什么、何时选、不负责什么
- [ ] `skill_manual` 按「目标 / 业务规则 / 前置与产出」组织，2000 字以内
- [ ] 手册没有重复步骤 4 列出的平台通用规则
- [ ] 业务规则带理由，术语一致，工具名为注册名原文
- [ ] 至少三条 eval 用例，并在实际使用的模型上跑过

**结构**


- [ ] 每个 `skill_contract` 是合法 JSON，没有注释
- [ ] 枚举值全部为规范中的大写写法
- [ ] 没有把 `builtin_*` 写进 `toolNames` 或 `tools`

**工具**

- [ ] 每个写操作工具 `sideEffect` 为 `WRITE`，并配置了 `success`
- [ ] 每个工具都有 `success`、`error`、`label`
- [ ] 查询工具配置了 `extracts`，`key` 在 Skill 内唯一
- [ ] 写工具配置了 `idempotencyKey`
- [ ] `verify.tool` 是同一 Skill 中的 `NONE` 工具，且在 `toolNames` 中

**参数**

- [ ] 每个工具的 `args` 只包含该工具 inputSchema 中存在的参数
- [ ] 身份参数使用 `from: "platform.*"`
- [ ] 选填参数写了 `"required": false`
- [ ] `missing` 只出现在必填参数上
- [ ] `missing.tool` 在 `toolNames` 中，且不是参数所属的工具本身
- [ ] 没有 `from` + `sources` 含 `USER` 但不含 `MODEL` 的组合
- [ ] 列在 `args` 中且没有 `from`/`const` 的参数，`sources` 非空
- [ ] 没有在 `args` 中使用 `prior.`
- [ ] 所有 `shared.*` / `session.*` 引用都有对应的 `outputs.*.share` 写入

**产出与完成**

- [ ] 产出 key 不与平台字段同名
- [ ] 不一定写入的产出设置了 `"required": false`
- [ ] 写工具都声明了 `"sideEffect": "WRITE"`
- [ ] 配置了 `target` 时，它是本 Skill 的 `WRITE` 工具且在 `toolNames` 中
- [ ] `delegatable: true` 的 Skill 中没有 `WRITE` 工具

---

## 8. 常见错误

| 错误写法 | 后果 | 正确写法 |
|---|---|---|
| 每个工具复制同一整块 `args` | 共享值存在时会被强行注入到无关工具；查询会被意外过滤 | 每个工具只写自己的参数 |
| 选填参数配了 `missing` | 不生效，还会误导模型 | 去掉 `missing`，写 `"required": false` |
| `missing.tool` 指向工具本身 | 参数必填时形成"先调用自己"的死循环 | 指向能提供该数据的另一个查询工具 |
| 参数没写 `required`，实际是选填 | 默认必填，缺值时被拦截或追问 | 写 `"required": false` |
| `from: "shared.x"`，但没有任何 `share` 写入 `x` | 永远取不到值 | 在提供方 Skill 的 `outputs.x` 上配置 `share` |
| `from` + `sources: ["USER"]` | 绑定失败时反复追问 | `from` + `sources: ["MODEL"]` |
| 多用途 Skill 配了 `target` | 规划未指定时，所有节点都要求该写工具成功 | 去掉 `target`，交给规划按节点指定 |
| 产出 key 命名为 `name`、`userId` | 写入被拒绝 | 改为 `tagName`、`ownerUserId` 等 |
| 声明了产出但不总是写入，没写 `required: false` | 节点无法完成 | 写 `"required": false` |
| 写工具设 `"confirm": false` 期望免确认 | 仍需确认 | 同时在部署配置 `state.write-confirm-bypass-tools` 中加入工具名 |
| `NONE` 工具写 `"confirm": true` | Skill 加载失败 | 去掉 |
| 写工具没有 `success` | Skill 加载失败 | 补充 `success` |
| `target` 指向查询工具 | Skill 加载失败 | 指向 `WRITE` 工具，或不配 |

---

## 9. 能力工具

安装插件后，能力工具对所有节点可见，不必写入 `toolNames` 或 `contract.tools`。能力的通用用法由插件提供并自动拼入节点提示词，规划也会得知任一节点都能使用这些能力；技能手册只写与本业务相关的规则，不重复通用用法。能力工具的结果与业务工具一样落证据，下游节点可以直接使用。

- **命名**：与内置工具相同，必须以 `builtin_` 开头，后接小写字母、数字、下划线，总长不超过 64。示例工具名：`builtin_sample_lookup`。
- **展示名**：多语言文案放在 Infra 的 `UI_MESSAGE`（标签 `AGENT_RUNTIME`），编码为 `capability.{工具名}`（如 `capability.builtin_sample_lookup`）；插件只提供中文兜底。
- **用户可见文案**：插件生成的固定说明经 `CapabilityContext.text` 按请求语言取；文案放在 Infra 的 `UI_MESSAGE` / `AGENT_RUNTIME`（示例编码 `capability.builtin_sample_lookup.note`）。
