# miniapp-runtime-mcp

把运行中的微信小程序（经 First 的 CDP 代理）暴露给 AI 的 MCP stdio 服务。

## 前置

1. 微信 WMPF 版本有 First 对应配置：`First-main/frida/config/win/addresses.<版本>.json`
   （本机为 19027，微信 4.1.7.30，已确认可用）
2. 打开 First，点「启动调试」，再打开小程序
3. `pip install websockets`（本机已装 13.1）

## 启动

由 Claude Code 通过项目根 `.mcp.json` 自动拉起：

```json
{
  "mcpServers": {
    "miniapp-runtime": {
      "command": "python",
      "args": ["D:\burpchajian\miniapp-runtime-mcp\server.py"]
    }
  }
}
```

自测（不经过 MCP）：

```bash
python server.py --selftest
```

## 工具

| 工具 | 作用 |
|---|---|
| miniapp_status | 当前 target / context |
| miniapp_targets | 列出所有 page target |
| miniapp_attach | 按 appid / targetId 重挂 |
| miniapp_eval | 在 appservice 上下文执行 JS |
| miniapp_pages | 当前页面栈 + __wxConfig.pages |
| miniapp_storage_get / set | 读写 storage |
| miniapp_navigate | 运行时跳转页面 |
| miniapp_install_hooks | Hook wx.request / uploadFile / cloud.callFunction |
| miniapp_drain_calls | 取出 hook 记录 |
| miniapp_wx_request | 运行时发 wx.request（自带登录态/签名） |
| miniapp_cloud_call | 运行时调云函数 |
| miniapp_network_drain / body | 取出 CDP Network 捕获的业务请求 / 按 requestId 读响应体 |
| miniapp_page_info / methods / call_page | 读页面数据、列方法、直接调用页面方法 |
| miniapp_crawl | 自动遍历页面并用 Network 收集业务接口（限速使用） |
| miniapp_console_drain | 取出 console/log 事件 |

## 安全边界

- 只连接 127.0.0.1:62000，不出网
- 全部动作在小程序自身 JS 运行时、用户微信会话下执行
- 仅用于已授权目标；写操作只动自己的数据，改完恢复
