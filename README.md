# ConductorMCP

> **让 AI 直接驾驶 Burp Suite 的 MCP 指挥台**
>
> v1.0 · 作者：[沫颜]

ConductorMCP 是一款面向 **AI 辅助渗透测试** 的 Burp Suite Professional 插件。
它在 Burp 内部拉起一个标准 **MCP（Model Context Protocol）服务器**，把 Burp 的核心能力——代理历史、请求重放、爆破、主动扫描、带外交互、WebSocket、Cookie、范围管理、配置、分析等——封装成结构化 MCP 工具与资源，任何支持 MCP 的客户端（Claude Code、Cursor、自研 Agent 等）都能直接调用。

一句话：**AI 负责思考与编排，ConductorMCP 负责在 Burp 里执行。**

---

## 目录

- [核心特性](#核心特性)
- [架构](#架构)
- [安装](#安装)
- [连接 MCP 客户端](#连接-mcp-客户端)
- [五分钟上手](#五分钟上手)
- [Mission Control 看板](#mission-control-看板)
- [工具一览](#工具一览)
- [典型 AI 渗透工作流](#典型-ai-渗透工作流)
- [安全与合规](#安全与合规)
- [常见问题](#常见问题)

---

## 核心特性

| 特性 | 说明 |
|---|---|
| **AI 原生** | 不是给 AI 一个 HTTP 封装，而是把 Burp 的全量能力变成 130+ 个结构化工具，AI 可读历史、改包重放、发起扫描、带外验证、管理规则 |
| **Mission Control 指挥台** | 内置 Web 看板（`http://127.0.0.1:9878/`）：活动流、发现看板、抓包浏览、规则管理、接入信息五个页面，AI 与你实时协同 |
| **发现协作** | 专属工具 `finding_add / list / update / delete / export`，AI 确认或疑似漏洞时即时落板，你审阅改状态，一键导出 Markdown 报告素材 |
| **单条取证** | `proxy_history_item` 按索引回取任意一条流量全文（自动字符集解码），配合发现的 `request_index` 直接跳转证据 |
| **编码友好** | 响应体按 Content-Type charset 解码（UTF-8 / GBK / GB18030 自动探测），图片/压缩包等二进制内容识别为占位符而非乱码 |
| **稳定兼容** | 兼容 Burp Suite Professional 2025.1+（实测 2026.11.1）；因版本缺失的功能（如内嵌 AI 对话、Bambda、Organizer 列表）自动优雅降级并给出明确提示 |
| **纯本地** | 所有服务只监听 `127.0.0.1`，不向任何外部服务上传数据 |
| **全链路留痕** | AI 发出的每个请求都经过 Burp（进入代理历史），可复现、可回放、可审计 |

### 对渗透测试的价值

1. **把重复劳动交给 AI**：翻历史、分类接口、重放变体、差分对比、收集证据——这些最耗时的环节由 AI 经 MCP 完成，人专注判断与决策。
2. **测试过程可回溯**：AI 的每一步都落在 Burp 历史里（带索引），报告取证时直接回查原始请求/响应。
3. **人机协同闭环**：AI 落发现 → 你在看板确认/标记误报 → 发现驱动下一轮深挖；报告素材自动沉淀。
4. **降低工具门槛**：不懂 Burp 的每个面板也能工作——用自然语言下达任务，AI 调用合适的工具完成。
5. **保持专业工具链**：依然使用 Burp 的引擎（Repeater / Intruder / Scanner / Collaborator），结果与手工测试完全一致。

---

## 界面预览

**Mission Control · 活动流** — 代理 / 扫描 / WebSocket 事件实时滚动，支持类型过滤与关键字搜索。

![活动流](docs/img/mc-01-stream.png)

**发现看板** — AI 与人协作的漏洞记录：五级严重度、四种状态，证据内联展示，可编辑、改状态、导出 Markdown。

![发现看板](docs/img/mc-02-findings.png)

**抓包浏览** — 请求 / 响应左右双栏（可拖拽调宽），一键发送到 Repeater、直接记录为发现。

![抓包浏览](docs/img/mc-03-traffic.png)

**MCP 接入** — 各传输端点与客户端配置一键复制。

![MCP 接入](docs/img/mc-04-connect.png)

**Burp 插件界面** — Conductor Deck 白色控制台，左侧导航依次为控制台 / 接入端点 / 工具热力 / 活动日志 / 小程序 / 关于。

![控制台](docs/img/plugin-overview.png)

![接入端点](docs/img/plugin-endpoints.png)

![工具热力](docs/img/plugin-tools.png)

![活动日志](docs/img/plugin-logs.png)

![小程序运行时](docs/img/plugin-miniapp.png)

![关于](docs/img/plugin-about.png)

> 控制台活动流与活动日志中的 URL 主机部分已打码，其余内容保持原样。

---

## 小程序调试器（miniapp-debugger）

独立的小程序调试图形界面（作者：沫颜）。从 First 抽出的最小引擎，只做「启动调试」：
**9421 调试服务 + 62000 CDP 代理 + Frida 注入 `WeChatAppEx.exe`**，不需要先开 First 的完整 GUI。

**什么时候用：** 小程序渗透测试做动态调试时，配合本插件「小程序」页（启动桥）和 `miniapp_*` 工具使用。

**使用步骤：**

1. 双击 `miniapp-debugger/miniapp.bat` → 出现主界面（先别开小程序）
2. 点「启动调试」→ Frida 变绿，9421 / 62000 开始监听
3. 打开目标小程序 → 「小程序: 已连接」变绿
4. Burp → ConductorMCP →「小程序」→「启动桥」→「刷新状态」

![MiniApp Debugger](miniapp-debugger/docs/step3-connected.png)

完整步骤（含每一步截图）见 [miniapp-debugger/README.md](miniapp-debugger/README.md)。

---

## 架构

```
┌──────────────────────────────┐        ┌───────────────────────────────┐
│      MCP 客户端（AI）         │        │  浏览器（你）                  │
│  Claude Code / Cursor / 自研  │        │  http://127.0.0.1:9878/       │
└──────────────┬───────────────┘        └──────────────┬────────────────┘
               │ MCP（SSE :9876 / HTTP :9877 / stdio）  │ HTTP
               ▼                                       ▼
┌──────────────────────────────────────────────────────────────────────┐
│                    ConductorMCP（Burp 扩展）                          │
│  MCP Server  │  Tool Registry（130+ 工具）  │  Event Bus  │  Dashboard │
│       │              │                        │              │        │
│       └──── Bridge 层（Proxy / HTTP / Scanner / Repeater / …）───────┘ │
│                              │                                        │
│                       Montoya API                                     │
└──────────────────────────────┬───────────────────────────────────────┘
                               ▼
                    Burp Suite Professional
```

---

## 安装

### 环境要求

- **Burp Suite Professional** 2025.1 或更新版本（推荐 2026.x）
- Java 运行时由 Burp 自带，无需单独安装
- 支持 MCP 的 AI 客户端（Claude Code / Cursor / 等）

### 安装步骤

1. 打开 Burp Suite → **Extensions → Installed**
2. 点击 **Add**
3. Extension type 选择 **Java**
4. 选择 `ConductorMCP-1.0.jar` → **Next**
5. 顶部出现 **ConductorMCP** 标签页即安装成功

### 安装自检

- ConductorMCP 标签页显示：状态灯 **运行中**、SSE 端口 `9876`、HTTP 端口 `9877`
- 浏览器打开 `http://127.0.0.1:9878/` 能看到 Mission Control 看板
- 标签页活动日志出现 `MCP 服务已启动`、`Tools registered`

---

## 连接 MCP 客户端

### 方式一：SSE（推荐）

适用于 Claude Code、Cursor 等原生支持 SSE 的客户端：

```json
{
  "mcpServers": {
    "conductor": {
      "type": "sse",
      "url": "http://127.0.0.1:9876/"
    }
  }
}
```

标签页右上角的 **「复制 MCP 配置」** 按钮可一键复制以上配置。

### 方式二：Streamable HTTP

```json
{
  "mcpServers": {
    "conductor": {
      "type": "http",
      "url": "http://127.0.0.1:9877/"
    }
  }
}
```

### 方式三：stdio（客户端仅支持 stdio 时）

通过任意 SSE→stdio 代理桥接：

```
java -jar mcp-proxy.jar --sse-url http://127.0.0.1:9876
```

### 连接后确认

在 AI 客户端里执行 `burp_version` 或 `extension_info`，应返回 Burp 版本与 `ConductorMCP` 信息。

---

## 五分钟上手

**场景：你在 Burp 中正常浏览目标，AI 经 MCP 协助分析。**

```text
你：列出代理历史里的所有接口，按 host 和路径去重，标出带参数的
AI：调用 proxy_history → 汇总输出接口清单

你：第 3529 条请求发到 Repeater，改一下 id 参数再发一次
AI：proxy_history_item(3529) → 修改 → repeater_send → 返回结果

你：把这条请求去掉 Cookie 再发一次，和基线对比
AI：http_send_request（omit 凭据）→ 差分对比 → 结论

你：这个越权看起来是真的，记录到看板
AI：finding_add(title, severity=high, url, evidence, request_index=3529)
你：打开 http://127.0.0.1:9878/ 「发现」页审阅 → 改状态 → 导出 Markdown
```

**常用自然语言指令示例**

| 你说 | AI 调用的工具 |
|---|---|
| 搜一下历史里所有带 token 的请求 | `proxy_history_search` |
| 把这条请求的响应完整给我 | `proxy_history_item` |
| 对这个登录接口做未授权与越权对照 | `http_send_request` / `auth_diff` |
| 用 Intruder 跑一下这个参数 | `intruder_send` |
| 生成一个带外交互域名并投到回调参数 | `collaborator_generate_payload` |
| 对目标跑一次主动扫描 | `scanner_start_audit` |
| 导入这个 OpenAPI 文档批量生成请求 | `api_import_openapi` |
| 把发现的漏洞导出成 Markdown | `finding_export` |

---

## Mission Control 看板

地址：`http://127.0.0.1:9878/`

| 页面 | 能力 |
|---|---|
| **活动流** | 实时展示代理 / 扫描 / WebSocket 等 Burp 事件，支持类型过滤与关键字搜索，点击查看详情 |
| **发现** | AI 与人共用的发现看板：五级严重度、四种状态；可编辑、改状态、删除、手动新增；**持久化保存**（跟随 Burp 项目）；一键导出 Markdown |
| **抓包浏览** | 代理历史分页浏览：主机 / 方法 / 状态码 / 正则过滤；点行打开请求-响应**左右双栏**（可拖拽调宽）；支持复制、**发送到 Repeater**、**记录为发现** |
| **规则** | 代理拦截规则 / 全局流量规则 / 会话规则一览 |
| **MCP 接入** | 各传输端点、客户端配置示例、AI 协作工作流提示，一键复制 |

> 提示：发现数据保存在 Burp 项目的扩展数据中。使用 **Temporary Project** 时关闭 Burp 即丢失；需要长期保留请在 Burp 中保存磁盘项目。

---

## 工具一览

内置 **130+ 个 MCP 工具**、14 个资源，覆盖：

| 类别 | 能力 |
|---|---|
| **代理 Proxy** | 历史查询/搜索/单条全文、标注、拦截开关、请求/响应拦截规则 |
| **HTTP** | 发送请求、批量发送、原始字节发送、全局流量规则、编码辅助 |
| **Scanner** | 爬虫、主动审计、扫描任务管理、问题读取、自定义 BCheck / 脚本检查 |
| **Repeater / Intruder** | 发送到 Repeater、Intruder 建任务/配置载荷 |
| **Collaborator** | 创建客户端、生成带外载荷、轮询交互（盲打 SSRF/XSS 必备） |
| **WebSocket** | 建立连接、收发消息、拦截规则、历史检索 |
| **Sitemap / Scope** | 站点树查询、范围包含/排除与校验 |
| **Comparer / Decoder / Utilities** | 差异对比、编解码与哈希、URL/正则/时间辅助 |
| **AuthDiff / ApiImport / PassiveIntel** | 鉴权差异检测、OpenAPI 导入、历史敏感信息被动扫描 |
| **Findings** | 发现看板的增删改查与导出 |
| **其他** | Cookie 罐、持久化、项目信息、配置、事件订阅、扩展自省等 |

> 工具名与参数以客户端内 `tools/list` 为准；不同 Burp 版本下个别工具（AI 对话、Bambda、Organizer 列表）会自动降级并返回明确提示。

---

## 典型 AI 渗透工作流

```text
① 侦察     AI 读历史 / 被动情报扫描 / Sitemap 梳理，产出接口清单
② 认证     未登录基线 vs 带凭证基线；认证接口按流程探测
③ 越权     换 id / 换租户 / 换角色；AuthDiff 多身份对照
④ 漏洞面   注入 / SSRF（配合 Collaborator）/ XSS / 上传 / 逻辑与竞态
⑤ 取证     每条结论 finding_add 落板（附请求索引与证据片段）
⑥ 复核     你在看板确认或标记误报；确认项继续深挖升链
⑦ 报告     finding_export 导出 Markdown → 按需整理成正式报告
```

全程每个请求都经过 Burp，随时可在历史里复现。

---

## 安全与合规

- 所有 MCP / Dashboard 服务仅监听 `127.0.0.1`，不对外暴露，不上传任何数据
- 请仅在 **已获得明确授权** 的目标上使用本工具
- 建议在专用 Burp 项目中工作，并对 AI 会话中出现的敏感数据保持审慎
- 发现的证据与报告素材保存在本地，导出前请评估分享范围

---

## 常见问题

**Q：AI 客户端报连接失败？**
A：确认 Burp 中 ConductorMCP 处于「运行中」，端口未被占用；客户端侧执行重连（Claude Code 中为 `/mcp`）。

**Q：看板能打开，但 AI 工具不可用？**
A：SSE（9876）与 HTTP（9877）是 MCP 通道，Dashboard（9878）只是网页；两者独立运行，检查客户端是否连到 9876。

**Q：某些工具提示 not available？**
A：内嵌 AI 对话（Burp 2025.2+）、Bambda（2025.4+）、Organizer 列表（2025.7+）依赖 Burp 版本；升级 Burp 后自动启用。

**Q：发现数据重启后不见了？**
A：Temporary Project 不落盘。请在 Burp 中保存磁盘项目后使用。

**Q：想更换 MCP 端口？**
A：标签页控制条可修改 SSE / HTTP 端口后点击「重启」。

---

## 版本

| 版本 | 日期 | 说明 |
|---|---|---|
| v1.0 | 2026-12 | 首个版本 |

**作者：沫颜**

---

## 下载

- 最新版本：[GitHub Releases](https://github.com/moyan222/conductor-mcp/releases)
- 当前版本：`ConductorMCP-1.0.jar`

安装：Burp Suite → Extensions → Add → Java → 选择该 jar。
