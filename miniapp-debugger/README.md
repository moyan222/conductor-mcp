# MiniApp Debugger

**作者：沫颜**

从 [First](https://github.com/vs-olitus/First) 的调试引擎抽出来的独立图形界面。
只做一件事：**启动调试**（9421 调试服务 + 62000 CDP 代理 + Frida 注入 `WeChatAppEx.exe`），
不启动 First 的完整 GUI。

![MiniApp Debugger](docs/preview.png)

## 什么时候使用

- 小程序渗透测试做**动态调试**时：只需要「启动调试」这一步，不想开 First 整个 GUI
- 配合 Burp `ConductorMCP` 插件「小程序」页（启动桥）使用，之后即可用 `miniapp_*` 工具抓接口 / 遍历页面
- 需要 First 的其他功能（路由导航、云函数分析、提取等）时，直接开 First 即可
- **First 和 MiniApp Debugger 二选一**：两者都会占 9421 / 62000，不要同时启动

## 前置

- Python 3.10+
- 依赖：`pip install -r requirements.txt`
- 微信 WMPF 版本要在 `frida/config/win/addresses.<版本>.json` 里（macOS 用 `frida/config/mac`）
- 微信已登录、目标小程序可以正常打开
- **顺序必须是：先启动调试 → 再打开目标小程序**；启动调试前不要先开小程序

## 使用步骤

### 步骤 1：双击 `miniapp.bat` 打开主界面

出现「未启动」的白色控制台，此时不要先打开小程序。

![步骤1：主界面](docs/step1-idle.png)

### 步骤 2：点击「启动调试」

点 **①「启动调试」** 后，日志出现：

- `[server] debug server running on ws://localhost:9421`
- `[server] proxy server running on ws://localhost:62000`
- `[frida] injected pid=..., version=...`

状态栏 **Frida 变绿**、右上角变「运行中」、状态「运行中 · 等待小程序连接」。

![步骤2：启动调试](docs/step2-running.png)

### 步骤 3：打开目标小程序

在微信中打开目标小程序，状态栏 **③「小程序: 已连接」变绿**，
状态文字变为「Frida 已注入 · 小程序已连接」，日志出现 `[miniapp] miniapp client connected`。

![步骤3：小程序已连接](docs/step3-connected.png)

### 步骤 4：在 Burp 插件里启动桥

Burp → ConductorMCP →「小程序」页 → 点「启动桥」→ 点「刷新状态」：

![步骤4：Burp 小程序页](../docs/img/plugin-miniapp.png)

桥启动后即可使用 `miniapp_*` 工具（页面路由、抓当前页接口、`miniapp_crawl` 等）。

### 步骤 5（可选）：用 Chrome DevTools 手动调试

- 界面「DevTools 地址」显示 `devtools://devtools/bundled/inspector.html?ws=127.0.0.1:62000`
- 点 **⑤「复制地址」**，到 Chrome 地址栏粘贴打开即可
- 只做自动化测试 / 走 Burp 插件工具时**不需要**这一步

## 停止

- 点「停止」：端口 9421 / 62000 关闭，Frida 脚本卸载
- 直接关闭窗口也会自动停止

## 常见问题

| 现象 | 处理 |
|---|---|
| Frida 注入失败 / `version config not found` | 检查 `frida/config/win/addresses.<WMPF版本>.json` 是否存在（WMPF 版本见 `WeChatAppEx.exe` 路径） |
| `CDP connection is not open` | 重新点「启动调试」；关掉其他占用 62000 的客户端（First / DevTools / 重复 bridge） |
| 小程序一直未连接 | 先点「启动调试」，再打开（或重新打开）小程序 |
| 端口被占 | 关闭 First 的「启动调试」或已开着的 MiniApp Debugger（同时只允许一个） |

## 说明

- 同一时间只允许一个 CDP 客户端占用 62000 端口
- 停止调试会关闭 9421 / 62000 并卸载 Frida 脚本
- 运行异常会写入 `miniapp_error.log`

## 致谢

调试引擎与 Frida hook 来自 First（vs-olitus/First）；本项目的独立 GUI、启动器与打包由沫颜维护。
