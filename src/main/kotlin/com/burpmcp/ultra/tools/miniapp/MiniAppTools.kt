package com.burpmcp.ultra.tools.miniapp

import com.burpmcp.ultra.bridge.MiniAppBridge
import com.burpmcp.ultra.bridge.MiniAppFormat
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.serialization.json.JsonObject

/**
 * MCP tools that expose the running WeChat mini-program through the local
 * miniapp-runtime bridge (First + CDP).
 *
 * The bridge must be running (Burp tab -> 小程序 -> 启动桥, or
 * `python server.py --http-port 6399`), and First must be in "启动调试".
 */
object MiniAppTools {

    private data class ToolDef(val name: String, val description: String)

    private val TOOLS = listOf(
        ToolDef("miniapp_status", "小程序运行时状态：桥连接、CDP target、appservice 上下文。"),
        ToolDef("miniapp_targets", "列出 CDP 中所有小程序 page target（标题/URL）。"),
        ToolDef("miniapp_attach", "重新挂载小程序：参数 appid 或 target_id。"),
        ToolDef("miniapp_reconnect", "重建 CDP 连接并重新发现 appservice 上下文。"),
        ToolDef("miniapp_pages", "获取当前页面栈与 __wxConfig.pages 全量路由。"),
        ToolDef("miniapp_eval", "在小程序 appservice 上下文执行 JS：参数 expression、await_promise。"),
        ToolDef("miniapp_storage_get", "读取小程序 storage：可选参数 key。"),
        ToolDef("miniapp_storage_set", "写入小程序 storage：参数 key、value（仅授权测试）。"),
        ToolDef("miniapp_navigate", "运行时跳转页面：参数 url。"),
        ToolDef("miniapp_install_hooks", "Hook wx.request / wx.uploadFile / wx.cloud.callFunction 到内存队列。"),
        ToolDef("miniapp_drain_calls", "取出并清空 Hook 记录。"),
        ToolDef("miniapp_wx_request", "运行时发 wx.request：method / url / data / header / timeout。"),
        ToolDef("miniapp_cloud_call", "运行时调用云函数：name / data。"),
        ToolDef("miniapp_network_drain", "取出 CDP Network 捕获：only_api 默认 true；clear=false 时保留缓冲便于重复查看。"),
        ToolDef("miniapp_network_body", "按 request_id 读取响应体。"),
        ToolDef("miniapp_page_info", "读取当前页面 route / options / data。"),
        ToolDef("miniapp_page_methods", "列出当前页面实例方法名。"),
        ToolDef("miniapp_call_page", "调用当前页面方法：method、args 数组。"),
        ToolDef("miniapp_crawl", "自动遍历页面并采集业务接口：max_pages / delay_ms / time_budget_ms / prefix / offset。"),
        ToolDef("miniapp_console_drain", "取出 console / log 事件。")
    )

    fun register(server: Server) {
        TOOLS.forEach { def ->
            server.addTool(
                name = def.name,
                description = def.description
            ) { request ->
                try {
                    val args = request.params.arguments ?: emptyMap()
                    val json = JsonObject(args)
                    val result = MiniAppBridge.call(def.name, json)
                    CallToolResult(content = listOf(TextContent(MiniAppFormat.pretty(result))))
                } catch (e: Exception) {
                    val msg = (e.message ?: "unknown").replace("\"", "'")
                    CallToolResult(
                        content = listOf(TextContent("{\"error\":\"$msg\"}")),
                        isError = true
                    )
                }
            }
        }
    }
}
