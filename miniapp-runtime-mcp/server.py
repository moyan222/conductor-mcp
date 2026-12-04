#!/usr/bin/env python3
"""
miniapp-runtime-mcp — drive a running WeChat mini-program through the First
CDP proxy (ws://127.0.0.1:62000) and expose it to AI agents via MCP (stdio).

Security: this server only connects to 127.0.0.1. All actions run inside the
mini-program's own JS runtime, under the user's WeChat session. Use only on
targets you are authorized to test.

Start (standalone self-test):
    python server.py --selftest
Run as MCP server (stdio):
    python server.py [--port 62000] [--appid wx....]
"""

import argparse
import asyncio
import json
import sys
import threading
import time
from typing import Any, Dict, List, Optional
from urllib.parse import urlparse

try:
    import websockets
except ImportError:
    sys.stderr.write("missing dependency: pip install websockets\n")
    raise

CDP_URL = "ws://127.0.0.1:{port}"
MAX_TEXT = 20000


# ────────────────────────────── CDP client ──────────────────────────────
class CDPClient:
    def __init__(self, port: int = 62000, appid: Optional[str] = None, target_id: Optional[str] = None):
        self.port = port
        self.appid = appid
        self.target_id = target_id
        self.loop = asyncio.new_event_loop()
        self.ready = threading.Event()
        self.error: Optional[str] = None
        self.ws = None
        self.session: Optional[str] = None
        self.context: Optional[int] = None
        self.target: Optional[Dict[str, Any]] = None
        self.contexts: List[Dict[str, Any]] = []
        self.pending: Dict[int, asyncio.Future] = {}
        self.next_id = 1
        self.events: List[Dict[str, Any]] = []
        self.net: Dict[str, Dict[str, Any]] = {}
        self.net_order: List[str] = []
        self.reader = None
        self.closed = False

        threading.Thread(target=self._thread_main, daemon=True).start()
        self.ready.wait(15)
        if self.error:
            raise RuntimeError(self.error)

    # -- lifecycle ------------------------------------------------------
    def _thread_main(self):
        asyncio.set_event_loop(self.loop)
        try:
            self.loop.run_until_complete(self._connect())
        except Exception as exc:  # noqa: BLE001
            self.error = f"{type(exc).__name__}: {exc}"
            self.ready.set()
            return
        self.ready.set()
        self.loop.run_forever()

    async def _connect(self):
        self.closed = False
        self.ws = await websockets.connect(CDP_URL.format(port=self.port), max_size=50_000_000)
        self.reader = asyncio.create_task(self._reader())

        targets = await self._request("Target.getTargets")
        target = self._pick_target(targets.get("result", {}).get("targetInfos", []))
        if not target:
            raise RuntimeError("mini-program page target not found (open a mini-program first)")
        self.target = target

        res = await self._request("Target.attachToTarget", {"targetId": target["targetId"], "flatten": True})
        self.session = res.get("result", {}).get("sessionId")
        if not self.session:
            raise RuntimeError(f"attach failed: {json.dumps(res, ensure_ascii=False)[:300]}")

        self.contexts = []
        await self._request("Runtime.enable", {}, session=True)
        self.context = None
        for _ in range(15):
            await asyncio.sleep(0.2)
            self.context = await self._find_app_context()
            if self.context is not None:
                break
        if self.context is None:
            raise RuntimeError("appservice JS context not found (wx/getCurrentPages unavailable)")

        for domain in ("Network.enable", "Console.enable", "Log.enable"):
            try:
                await self._request(domain, {}, session=True)
            except Exception:  # noqa: BLE001
                pass

    async def _reader(self):
        try:
            async for raw in self.ws:
                try:
                    data = json.loads(raw)
                except Exception:  # noqa: BLE001
                    continue
                if "id" in data:
                    fut = self.pending.pop(data["id"], None)
                    if fut and not fut.done():
                        fut.set_result(data)
                    continue
                method = data.get("method", "")
                params = data.get("params") or {}
                if method == "Runtime.executionContextCreated":
                    self.contexts.append(data["params"]["context"])
                elif method == "Network.requestWillBeSent":
                    rid = params.get("requestId")
                    req = params.get("request") or {}
                    if rid:
                        self.net[rid] = {
                            "requestId": rid,
                            "type": params.get("type"),
                            "method": req.get("method"),
                            "url": req.get("url"),
                            "postData": req.get("postData"),
                            "headers": req.get("headers"),
                            "ts": params.get("timestamp"),
                        }
                        if rid not in self.net_order:
                            self.net_order.append(rid)
                elif method == "Network.responseReceived":
                    rid = params.get("requestId")
                    if rid:
                        entry = self.net.setdefault(rid, {"requestId": rid})
                        resp = params.get("response") or {}
                        entry["status"] = resp.get("status")
                        entry["mimeType"] = resp.get("mimeType")
                        entry["type"] = entry.get("type") or params.get("type")
                elif method == "Network.loadingFinished":
                    rid = params.get("requestId")
                    if rid and rid in self.net:
                        self.net[rid]["finished"] = True
                elif method == "Network.loadingFailed":
                    rid = params.get("requestId")
                    if rid:
                        entry = self.net.setdefault(rid, {"requestId": rid})
                        entry["failed"] = params.get("errorText")
                elif method:
                    self.events.append(data)
                    if len(self.events) > 5000:
                        self.events = self.events[-2000:]
        finally:
            if self.reader is asyncio.current_task():
                self.closed = True

    async def _request(self, method: str, params: Optional[Dict[str, Any]] = None,
                       session: bool = False, timeout: float = 12.0) -> Dict[str, Any]:
        if self.ws is None or self.closed:
            raise RuntimeError("CDP connection is not open")
        req_id = self.next_id
        self.next_id += 1
        fut = self.loop.create_future()
        self.pending[req_id] = fut
        msg: Dict[str, Any] = {"id": req_id, "method": method}
        if params is not None:
            msg["params"] = params
        if session and self.session:
            msg["sessionId"] = self.session
        await self.ws.send(json.dumps(msg))
        return await asyncio.wait_for(fut, timeout)

    def request(self, method: str, params: Optional[Dict[str, Any]] = None,
                session: bool = False, timeout: float = 12.0) -> Dict[str, Any]:
        return asyncio.run_coroutine_threadsafe(
            self._request(method, params, session, timeout), self.loop
        ).result(timeout + 3)

    # -- target / context discovery ------------------------------------
    def _pick_target(self, infos: List[Dict[str, Any]]) -> Optional[Dict[str, Any]]:
        pages = [t for t in infos if t.get("type") == "page"]
        if self.target_id:
            for t in pages:
                if t.get("targetId") == self.target_id:
                    return t
        if self.appid:
            for t in pages:
                if f"/{self.appid}/" in (t.get("url") or ""):
                    return t
        for t in pages:
            url = t.get("url") or ""
            if "servicewechat.com/" in url and "preload-" not in url:
                return t
        return pages[0] if pages else None

    async def _find_app_context(self) -> Optional[int]:
        probe = "(typeof getCurrentPages==='function' && typeof wx==='object')"
        seen = set()
        for ctx in list(self.contexts):
            cid = ctx.get("id")
            if cid in seen:
                continue
            seen.add(cid)
            aux = ctx.get("auxData") or {}
            if aux.get("type") != "default":
                continue
            try:
                res = await self._request(
                    "Runtime.evaluate",
                    {"expression": probe, "contextId": cid, "returnByValue": True},
                    session=True,
                )
                value = (res.get("result") or {}).get("result", {}).get("value")
                if value is True:
                    return cid
            except Exception:  # noqa: BLE001
                continue
        return None

    async def _reconnect(self):
        for fut in list(self.pending.values()):
            if not fut.done():
                fut.set_exception(RuntimeError("CDP reconnected"))
        self.pending.clear()
        old_reader = self.reader
        if old_reader is not None:
            old_reader.cancel()
            try:
                await old_reader
            except BaseException:  # noqa: BLE001
                pass
        try:
            if self.ws is not None:
                await self.ws.close()
        except Exception:  # noqa: BLE001
            pass
        self.reader = None
        self.ws = None
        self.session = None
        self.context = None
        self.contexts = []
        self.net = {}
        self.net_order = []
        await self._connect()

    def recover(self):
        asyncio.run_coroutine_threadsafe(self._reconnect(), self.loop).result(20)

    def attach(self, appid: Optional[str] = None, target_id: Optional[str] = None):
        if appid is not None:
            self.appid = appid
        if target_id is not None:
            self.target_id = target_id
        self.recover()

    # -- evaluate --------------------------------------------------------
    def evaluate(self, expression: str, await_promise: bool = False, timeout: float = 12.0) -> Dict[str, Any]:
        params = {
            "expression": expression,
            "returnByValue": True,
            "generatePreview": True,
            "awaitPromise": await_promise,
            "userGesture": True,
        }
        if self.context is None:
            try:
                self.recover()
            except Exception:  # noqa: BLE001
                pass
        if self.context is not None:
            params["contextId"] = self.context
        for attempt in (1, 2):
            try:
                res = self.request("Runtime.evaluate", params, session=True, timeout=timeout)
                if "error" in res and attempt == 1:
                    self.recover()
                    continue
                return res
            except Exception:  # noqa: BLE001
                if attempt == 1:
                    self.recover()
                    continue
                raise
        raise RuntimeError("evaluate failed after reconnect")

    def evaluate_value(self, expression: str, await_promise: bool = False, timeout: float = 12.0) -> Any:
        res = self.evaluate(expression, await_promise=await_promise, timeout=timeout)
        result = res.get("result") or {}
        if "exceptionDetails" in result:
            details = result["exceptionDetails"]
            exc = (details.get("exception") or {}).get("description") or details.get("text")
            raise RuntimeError(f"JS exception: {exc}")
        value = (result.get("result") or {})
        if "value" in value:
            return value["value"]
        return value.get("description")

    def close(self):
        try:
            asyncio.run_coroutine_threadsafe(self.ws.close(), self.loop).result(5)
        except Exception:  # noqa: BLE001
            pass


# ────────────────────────────── helpers ─────────────────────────────────
HOOK_JS = r"""
(function () {
  if (!globalThis.__mcp_calls) globalThis.__mcp_calls = [];
  if (globalThis.__mcp_hooks_installed) return 'hooks already installed';
  var push = function (o) {
    try {
      globalThis.__mcp_calls.push(o);
      if (globalThis.__mcp_calls.length > 800) globalThis.__mcp_calls.splice(0, 300);
    } catch (e) {}
  };
  try {
    var oreq = wx.request;
    wx.request = function (opt) {
      try { push({kind:'wx.request', ts:Date.now(), method:(opt&&opt.method)||'GET', url:opt&&opt.url, data:opt&&opt.data, header:opt&&opt.header}); } catch (e) {}
      return oreq.apply(this, arguments);
    };
  } catch (e) {}
  try {
    var oupl = wx.uploadFile;
    wx.uploadFile = function (opt) {
      try { push({kind:'wx.uploadFile', ts:Date.now(), url:opt&&opt.url, name:opt&&opt.name, formData:opt&&opt.formData, filePath:opt&&opt.filePath}); } catch (e) {}
      return oupl.apply(this, arguments);
    };
  } catch (e) {}
  try {
    if (wx.cloud && wx.cloud.callFunction) {
      var oc = wx.cloud.callFunction;
      wx.cloud.callFunction = function (opt) {
        try { push({kind:'wx.cloud.callFunction', ts:Date.now(), name:opt&&opt.name, data:opt&&opt.data}); } catch (e) {}
        return oc.apply(this, arguments);
      };
    }
  } catch (e) {}
  globalThis.__mcp_hooks_installed = true;
  return 'hooks installed';
})()
"""

PAGES_JS = r"""
(function () {
  try {
    var cur = (typeof getCurrentPages === 'function') ? getCurrentPages().map(function (p) { return p.route; }) : [];
    var cfg = null;
    try { if (typeof __wxConfig !== 'undefined' && __wxConfig.pages) cfg = __wxConfig.pages; } catch (e) {}
    return JSON.stringify({current: cur, pages: cfg});
  } catch (e) { return 'ERR:' + e; }
})()
"""

DRAIN_JS = r"""
(function () {
  if (!globalThis.__mcp_calls) return '[]';
  var out = globalThis.__mcp_calls.splice(0, 1000);
  return JSON.stringify(out);
})()
"""


def _json_text(value: Any) -> str:
    text = value if isinstance(value, str) else json.dumps(value, ensure_ascii=False, indent=2)
    if len(text) > MAX_TEXT:
        text = text[:MAX_TEXT] + f"\n... (truncated, total {len(text)} chars)"
    return text


def _parse_eval_value(value: Any) -> Any:
    if isinstance(value, str) and value[:1] in ("{", "["):
        try:
            return json.loads(value)
        except Exception:  # noqa: BLE001
            return value
    return value


def do_status(client: CDPClient) -> Any:
    t = client.target or {}
    return {
        "connected": True,
        "port": client.port,
        "target": {"targetId": t.get("targetId"), "title": t.get("title"), "url": t.get("url")},
        "contextId": client.context,
    }


def do_targets(client: CDPClient) -> Any:
    res = client.request("Target.getTargets")
    return res.get("result", {}).get("targetInfos", [])


def do_eval(client: CDPClient, expression: str, await_promise: bool = False) -> Any:
    value = client.evaluate_value(expression, await_promise=await_promise)
    return _parse_eval_value(value)


def do_pages(client: CDPClient) -> Any:
    return _parse_eval_value(client.evaluate_value(PAGES_JS))


def do_storage_get(client: CDPClient, key: Optional[str] = None) -> Any:
    if key is None:
        expr = "JSON.stringify(wx.getStorageInfoSync())"
    else:
        expr = f"JSON.stringify(wx.getStorageSync({json.dumps(key, ensure_ascii=False)}))"
    return _parse_eval_value(client.evaluate_value(expr))


def do_storage_set(client: CDPClient, key: str, value: Any) -> Any:
    expr = f"wx.setStorageSync({json.dumps(key, ensure_ascii=False)}, {json.dumps(value, ensure_ascii=False)}); 'ok'"
    return client.evaluate_value(expr)


def do_navigate(client: CDPClient, url: str) -> Any:
    expr = f"wx.navigateTo({{url: {json.dumps(url, ensure_ascii=False)} }}); 'ok'"
    return client.evaluate_value(expr)


def do_install_hooks(client: CDPClient) -> Any:
    return client.evaluate_value(HOOK_JS)


def do_drain_calls(client: CDPClient) -> Any:
    return _parse_eval_value(client.evaluate_value(DRAIN_JS))


def do_wx_request(client: CDPClient, method: str, url: str, data: Any = None,
                  header: Optional[Dict[str, Any]] = None, timeout: int = 15000) -> Any:
    data_js = json.dumps(data, ensure_ascii=False) if data is not None else "undefined"
    expr = (
        "new Promise(function(resolve){try{"
        "wx.request({"
        f"url:{json.dumps(url, ensure_ascii=False)},"
        f"method:{json.dumps(method.upper())},"
        f"header:{json.dumps(header or {}, ensure_ascii=False)},"
        f"data:{data_js},"
        f"timeout:{int(timeout)},"
        "success:function(r){resolve({ok:true,statusCode:r.statusCode,data:r.data,header:r.header})},"
        "fail:function(e){resolve({ok:false,err:String((e&&e.errMsg)||e)})}"
        "})}catch(e){resolve({ok:false,err:String(e)})}})"
    )
    return do_eval(client, expr, await_promise=True)


def do_cloud_call(client: CDPClient, name: str, data: Any = None) -> Any:
    data_js = json.dumps(data, ensure_ascii=False) if data is not None else "undefined"
    expr = (
        "new Promise(function(resolve){try{"
        "wx.cloud.callFunction({"
        f"name:{json.dumps(name, ensure_ascii=False)},"
        f"data:{data_js},"
        "success:function(r){resolve({ok:true,result:r.result})},"
        "fail:function(e){resolve({ok:false,err:String((e&&e.errMsg)||e)})}"
        "})}catch(e){resolve({ok:false,err:String(e)})}})"
    )
    return do_eval(client, expr, await_promise=True)


STATIC_EXT = (".png", ".jpg", ".jpeg", ".gif", ".svg", ".webp", ".css", ".js", ".ico", ".woff", ".woff2", ".ttf")


def do_network_drain(client: CDPClient, only_api: bool = True, clear: bool = True) -> Any:
    out = []
    for rid in list(client.net_order):
        e = client.net.get(rid)
        if not e or not e.get("url"):
            continue
        u = e["url"]
        if u.startswith(("data:", "blob:")):
            continue
        if only_api:
            if "wxgateway.com" in u:
                continue
            if "servicewechat.com" in u:
                continue
            if urlparse(u).path.lower().endswith(STATIC_EXT):
                continue
        out.append({
            "requestId": rid,
            "type": e.get("type"),
            "method": e.get("method"),
            "url": u,
            "status": e.get("status"),
            "mimeType": e.get("mimeType"),
            "postData": (e.get("postData") or "")[:1000],
            "finished": e.get("finished"),
            "failed": e.get("failed"),
        })
    if clear:
        client.net.clear()
        client.net_order.clear()
    return out


def do_network_body(client: CDPClient, request_id: str) -> Any:
    res = client.request("Network.getResponseBody", {"requestId": request_id}, session=True)
    if "error" in res:
        raise RuntimeError((res.get("error") or {}).get("message") or "getResponseBody failed")
    result = res.get("result") or {}
    body = result.get("body") or ""
    return {
        "requestId": request_id,
        "base64Encoded": bool(result.get("base64Encoded")),
        "length": len(body),
        "body": body[:MAX_TEXT],
    }


def do_console_drain(client: CDPClient) -> Any:
    out = []
    keep = []
    for ev in client.events:
        if ev.get("method") in ("Runtime.consoleAPICalled", "Log.entryAdded"):
            out.append(ev)
        else:
            keep.append(ev)
    client.events = keep
    return out


def do_network_clear(client: CDPClient) -> Any:
    items = do_network_drain(client, only_api=False, clear=True)
    return {"cleared": len(items)}


def do_page_info(client: CDPClient) -> Any:
    expr = r"""
(function(){
  try{
    var ps=getCurrentPages(); var p=ps[ps.length-1];
    if(!p) return 'ERR:no page';
    var d={}; try{ d=JSON.parse(JSON.stringify(p.data||{})); }catch(e){ d=String(e); }
    return JSON.stringify({route:p.route, options:p.options||{}, data:d});
  }catch(e){ return 'ERR:'+e; }
})()
"""
    return _parse_eval_value(client.evaluate_value(expr))


def do_call_page(client: CDPClient, method: str, args: Any = None) -> Any:
    args_js = json.dumps(args if args is not None else [], ensure_ascii=False)
    m = json.dumps(method)
    expr = (
        "(function(){try{var ps=getCurrentPages();var p=ps[ps.length-1];"
        "if(!p) return 'ERR:no page';"
        f"if(typeof p[{m}]!=='function') return 'ERR:method not found: '+{m};"
        f"var r=p[{m}].apply(p,{args_js});"
        "return JSON.stringify({ok:true,result:r});"
        "}catch(e){return 'ERR:'+e}})()"
    )
    return _parse_eval_value(client.evaluate_value(expr))


def do_crawl(client: CDPClient, max_pages: int = 20, delay_ms: int = 900,
             prefix: str = "", time_budget_ms: int = 20000, offset: int = 0) -> Any:
    pages = list((do_pages(client).get("pages") or []))
    if prefix:
        pages = [p for p in pages if p.startswith(prefix)]
    pages = pages[max(0, int(offset)):]
    pages = pages[: max(1, int(max_pages))]

    deadline = time.time() + max(5.0, time_budget_ms / 1000.0)
    results = []
    unique: Dict[Any, Any] = {}
    consecutive_failures = 0
    stopped = None
    for page in pages:
        if time.time() > deadline:
            break
        url = "/" + page
        entry: Dict[str, Any] = {"page": page}
        try:
            client.net.clear()
            client.net_order.clear()
            client.evaluate_value(f"wx.reLaunch({{url:{json.dumps(url)}}}); 'ok'", timeout=8.0)
            time.sleep(max(0.3, delay_ms / 1000.0))
            try:
                reached = _parse_eval_value(client.evaluate_value(
                    "(function(){var ps=getCurrentPages();return ps.length?ps[ps.length-1].route:''})()",
                    timeout=6.0,
                ))
            except Exception:  # noqa: BLE001
                reached = None
            entry["reached"] = reached
            reqs = do_network_drain(client, only_api=True, clear=True)
            entry["request_count"] = len(reqs)
            entry["requests"] = reqs[:40]
            for r in reqs:
                u = r.get("url") or ""
                unique[(r.get("method") or "GET", u.split("?")[0])] = True
            consecutive_failures = 0
        except Exception as exc:  # noqa: BLE001
            entry["error"] = f"{type(exc).__name__}: {exc}"
            consecutive_failures += 1
        results.append(entry)
        if consecutive_failures >= 2:
            stopped = "consecutive_failures"
            break

    try:
        client.evaluate_value("wx.reLaunch({url:'/pages/index/index'}); 'ok'")
    except Exception:  # noqa: BLE001
        pass

    return {
        "crawled": len(results),
        "remaining": pages[len(results):],
        "stopped": stopped,
        "unique_apis": [{"method": m, "url": u} for (m, u) in sorted(unique.keys())],
        "pages": results,
    }


def do_page_methods(client: CDPClient) -> Any:
    expr = r"""
(function(){try{
  var ps=getCurrentPages(); var p=ps[ps.length-1]; if(!p) return 'ERR:no page';
  var names=[]; var o=p; var guard=0;
  while(o && o!==Object.prototype && guard<5){
    names=names.concat(Object.getOwnPropertyNames(o)); o=Object.getPrototypeOf(o); guard++;
  }
  names=Array.from(new Set(names)).filter(function(n){return n!=='constructor'});
  return JSON.stringify({route:p.route, methods:names});
}catch(e){return 'ERR:'+e}})()
"""
    return _parse_eval_value(client.evaluate_value(expr))


def bridge_call(method: str, params: Dict[str, Any], port: int, appid: Optional[str]) -> Any:
    return call_tool(method, params, port, appid)


def http_serve(http_port: int, cdp_port: int, appid: Optional[str]):
    from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, fmt, *args):  # noqa: N802
            pass

        def _send(self, code: int, obj: Any):
            data = json.dumps(obj, ensure_ascii=False).encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def do_GET(self):  # noqa: N802
            if self.path == "/health":
                try:
                    c = get_client(cdp_port, appid)
                    self._send(200, {"ok": True, "cdp": do_status(c)})
                except Exception as exc:  # noqa: BLE001
                    self._send(200, {"ok": False, "error": f"{type(exc).__name__}: {exc}"})
            elif self.path == "/":
                self._send(200, {
                    "name": "miniapp-runtime-bridge",
                    "health": "GET /health",
                    "rpc": "POST /rpc {method, params}",
                })
            else:
                self._send(404, {"ok": False, "error": "not found"})

        def do_POST(self):  # noqa: N802
            if self.path != "/rpc":
                self._send(404, {"ok": False, "error": "not found"})
                return
            try:
                length = int(self.headers.get("Content-Length") or 0)
                req = json.loads(self.rfile.read(length) or b"{}")
            except Exception as exc:  # noqa: BLE001
                self._send(400, {"ok": False, "error": f"bad json: {exc}"})
                return
            method = req.get("method")
            params = req.get("params") or {}
            if not method:
                self._send(400, {"ok": False, "error": "method required"})
                return
            try:
                result = bridge_call(str(method), params, cdp_port, appid)
                self._send(200, {"ok": True, "result": result})
            except Exception as exc:  # noqa: BLE001
                self._send(200, {"ok": False, "error": f"{type(exc).__name__}: {exc}"})

    srv = ThreadingHTTPServer(("127.0.0.1", int(http_port)), Handler)
    sys.stderr.write(f"[bridge] listening on 127.0.0.1:{http_port} (cdp 127.0.0.1:{cdp_port})\n")
    sys.stderr.flush()
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        srv.server_close()


# ────────────────────────────── MCP server ──────────────────────────────
_client: Optional[CDPClient] = None


def get_client(port: int, appid: Optional[str]) -> CDPClient:
    global _client
    if _client is None:
        _client = CDPClient(port=port, appid=appid)
    return _client


TOOLS = [
    {
        "name": "miniapp_status",
        "description": "连接状态：当前挂载的小程序 target、URL、appservice 上下文 id。",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "miniapp_targets",
        "description": "列出 CDP 中所有 page target（含 appid/页面 URL），用于确认要挂哪个小程序。",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "miniapp_attach",
        "description": "重新挂载到指定小程序：按 appid 或 targetId。",
        "inputSchema": {
            "type": "object",
            "properties": {
                "appid": {"type": "string", "description": "如 wxd531fdfa20e84a95"},
                "target_id": {"type": "string"},
            },
        },
    },
    {
        "name": "miniapp_reconnect",
        "description": "强制重建 CDP 连接并重新发现 appservice 上下文（上下文丢失/超时后使用）。",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "miniapp_eval",
        "description": "在小程序 appservice 上下文执行任意 JS 表达式并返回结果（wx / getCurrentPages 可用）。",
        "inputSchema": {
            "type": "object",
            "properties": {
                "expression": {"type": "string"},
                "await_promise": {"type": "boolean", "default": False},
            },
            "required": ["expression"],
        },
    },
    {
        "name": "miniapp_pages",
        "description": "获取当前页面栈与 __wxConfig.pages 全量页面路由。",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "miniapp_storage_get",
        "description": "读取小程序 storage：不传 key 返回索引，传 key 返回该值。",
        "inputSchema": {"type": "object", "properties": {"key": {"type": "string"}}},
    },
    {
        "name": "miniapp_storage_set",
        "description": "写入小程序 storage（仅授权测试用）。",
        "inputSchema": {
            "type": "object",
            "properties": {"key": {"type": "string"}, "value": {}},
            "required": ["key", "value"],
        },
    },
    {
        "name": "miniapp_navigate",
        "description": "在运行时跳转到指定页面路由。",
        "inputSchema": {
            "type": "object",
            "properties": {"url": {"type": "string"}},
            "required": ["url"],
        },
    },
    {
        "name": "miniapp_install_hooks",
        "description": "Hook wx.request / wx.uploadFile / wx.cloud.callFunction，把调用记录进内存队列；配合 miniapp_drain_calls 取出。",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "miniapp_drain_calls",
        "description": "取出并清空 hook 累积的 wx.request / uploadFile / cloud.callFunction 调用记录。",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "miniapp_wx_request",
        "description": "在小程序运行时直接发 wx.request（自带登录态与签名逻辑），返回状态码与响应体。",
        "inputSchema": {
            "type": "object",
            "properties": {
                "method": {"type": "string", "default": "GET"},
                "url": {"type": "string"},
                "data": {},
                "header": {"type": "object"},
                "timeout": {"type": "integer", "default": 15000},
            },
            "required": ["url"],
        },
    },
    {
        "name": "miniapp_cloud_call",
        "description": "在小程序运行时调用云函数 wx.cloud.callFunction(name, data)。",
        "inputSchema": {
            "type": "object",
            "properties": {"name": {"type": "string"}, "data": {}},
            "required": ["name"],
        },
    },
    {
        "name": "miniapp_network_drain",
        "description": "取出 CDP Network 捕获的请求；clear=true 时清空（默认），clear=false 时保留缓冲，便于重复查看。",
        "inputSchema": {
            "type": "object",
            "properties": {
                "only_api": {"type": "boolean", "default": True},
                "clear": {"type": "boolean", "default": True},
            },
        },
    },
    {
        "name": "miniapp_network_clear",
        "description": "清空 CDP Network 缓冲，返回清空条数。",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "miniapp_network_body",
        "description": "按 requestId 读取某条请求的响应体（Network.getResponseBody）。",
        "inputSchema": {
            "type": "object",
            "properties": {"request_id": {"type": "string"}},
            "required": ["request_id"],
        },
    },
    {
        "name": "miniapp_page_methods",
        "description": "列出当前页面实例上的方法名（可配合 miniapp_call_page 触发业务逻辑）。",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "miniapp_page_info",
        "description": "读取当前页面实例：route、options、data（用于了解页面状态与参数）。",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "miniapp_call_page",
        "description": "调用当前页面实例上的方法（如 onLoad/onShow/业务函数），触发前端逻辑但不需要真实点击。",
        "inputSchema": {
            "type": "object",
            "properties": {
                "method": {"type": "string"},
                "args": {"type": "array", "description": "按顺序传给方法的参数"},
            },
            "required": ["method"],
        },
    },
    {
        "name": "miniapp_crawl",
        "description": "自动遍历页面：对每个路由 wx.reLaunch，并用 CDP Network 收集业务请求（已过滤静态资源/微信遥测）。有副作用（真实打开页面、触发读接口），限速使用。",
        "inputSchema": {
            "type": "object",
            "properties": {
                "max_pages": {"type": "integer", "default": 10},
                "delay_ms": {"type": "integer", "default": 900},
                "time_budget_ms": {"type": "integer", "default": 20000},
                "offset": {"type": "integer", "default": 0, "description": "从第 N 个匹配页面开始（分批续爬）"},
                "prefix": {"type": "string", "default": "", "description": "只爬指定前缀，如 pages-user/"},
            },
        },
    },
    {
        "name": "miniapp_console_drain",
        "description": "取出小程序 console / log 事件并清空。",
        "inputSchema": {"type": "object", "properties": {}},
    },
]


def call_tool(name: str, args: Dict[str, Any], port: int, appid: Optional[str]) -> Any:
    client = get_client(port, appid)
    if name == "miniapp_status":
        return do_status(client)
    if name == "miniapp_targets":
        return do_targets(client)
    if name == "miniapp_attach":
        client.attach(appid=args.get("appid"), target_id=args.get("target_id"))
        return do_status(client)
    if name == "miniapp_reconnect":
        global _client
        try:
            client.close()
        except Exception:  # noqa: BLE001
            pass
        _client = None
        return do_status(get_client(port, appid))
    if name == "miniapp_eval":
        return do_eval(client, args["expression"], bool(args.get("await_promise", False)))
    if name == "miniapp_pages":
        return do_pages(client)
    if name == "miniapp_storage_get":
        return do_storage_get(client, args.get("key"))
    if name == "miniapp_storage_set":
        return do_storage_set(client, args["key"], args.get("value"))
    if name == "miniapp_navigate":
        return do_navigate(client, args["url"])
    if name == "miniapp_install_hooks":
        return do_install_hooks(client)
    if name == "miniapp_drain_calls":
        return do_drain_calls(client)
    if name == "miniapp_wx_request":
        return do_wx_request(
            client,
            args.get("method", "GET"),
            args["url"],
            args.get("data"),
            args.get("header"),
            int(args.get("timeout", 15000)),
        )
    if name == "miniapp_cloud_call":
        return do_cloud_call(client, args["name"], args.get("data"))
    if name == "miniapp_network_drain":
        return do_network_drain(client, bool(args.get("only_api", True)), bool(args.get("clear", True)))
    if name == "miniapp_network_clear":
        return do_network_clear(client)
    if name == "miniapp_network_body":
        return do_network_body(client, args["request_id"])
    if name == "miniapp_page_methods":
        return do_page_methods(client)
    if name == "miniapp_page_info":
        return do_page_info(client)
    if name == "miniapp_call_page":
        return do_call_page(client, args["method"], args.get("args"))
    if name == "miniapp_crawl":
        return do_crawl(
            client,
            int(args.get("max_pages", 10)),
            int(args.get("delay_ms", 900)),
            args.get("prefix", ""),
            int(args.get("time_budget_ms", 20000)),
            int(args.get("offset", 0)),
        )
    if name == "miniapp_console_drain":
        return do_console_drain(client)
    raise RuntimeError(f"unknown tool: {name}")


def mcp_send(obj: Dict[str, Any]):
    sys.stdout.write(json.dumps(obj) + "\n")
    sys.stdout.flush()


def serve(port: int, appid: Optional[str]):
    try:
        sys.stdin.reconfigure(encoding="utf-8", errors="replace")
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    except Exception:  # noqa: BLE001
        pass
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            msg = json.loads(line)
        except Exception:  # noqa: BLE001
            continue
        method = msg.get("method")
        msg_id = msg.get("id")

        if method == "initialize":
            params = msg.get("params") or {}
            mcp_send({
                "jsonrpc": "2.0",
                "id": msg_id,
                "result": {
                    "protocolVersion": params.get("protocolVersion", "2024-11-05"),
                    "capabilities": {"tools": {}},
                    "serverInfo": {"name": "miniapp-runtime", "version": "0.1.0"},
                },
            })
        elif method in ("notifications/initialized", "initialized"):
            continue
        elif method == "ping":
            mcp_send({"jsonrpc": "2.0", "id": msg_id, "result": {}})
        elif method == "tools/list":
            mcp_send({"jsonrpc": "2.0", "id": msg_id, "result": {"tools": TOOLS}})
        elif method == "tools/call":
            params = msg.get("params") or {}
            tool_name = params.get("name")
            args = params.get("arguments") or {}
            try:
                result = call_tool(tool_name, args, port, appid)
                mcp_send({
                    "jsonrpc": "2.0",
                    "id": msg_id,
                    "result": {"content": [{"type": "text", "text": _json_text(result)}]},
                })
            except Exception as exc:  # noqa: BLE001
                mcp_send({
                    "jsonrpc": "2.0",
                    "id": msg_id,
                    "result": {
                        "content": [{"type": "text", "text": f"ERROR {type(exc).__name__}: {exc}"}],
                        "isError": True,
                    },
                })
        elif msg_id is not None:
            mcp_send({
                "jsonrpc": "2.0",
                "id": msg_id,
                "error": {"code": -32601, "message": f"method not found: {method}"},
            })


def selftest(port: int, appid: Optional[str]):
    client = CDPClient(port=port, appid=appid)
    print("STATUS:", json.dumps(do_status(client), ensure_ascii=False))
    print("PAGES:", json.dumps(do_pages(client), ensure_ascii=False)[:1200])
    print("EVAL:", json.dumps(do_eval(client, " [1+1, typeof wx, typeof getCurrentPages].join(',')"), ensure_ascii=False))
    print("STORAGE:", json.dumps(do_storage_get(client), ensure_ascii=False)[:800])
    client.close()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=62000)
    parser.add_argument("--appid", default=None)
    parser.add_argument("--http-port", type=int, default=0, help="serve a local HTTP bridge on this port")
    parser.add_argument("--selftest", action="store_true")
    args = parser.parse_args()
    if args.selftest:
        selftest(args.port, args.appid)
    elif args.http_port:
        http_serve(args.http_port, args.port, args.appid)
    else:
        serve(args.port, args.appid)


if __name__ == "__main__":
    main()
