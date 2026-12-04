# -*- coding: utf-8 -*-
"""Charset-aware request/response rendering for ProxyBridge (fix Chinese mojibake)."""
import io
import sys

P = "src/main/kotlin/com/burpmcp/ultra/bridge/ProxyBridge.kt"
s = io.open(P, encoding="utf-8").read()

helpers = '''    // ---------------------------------------------------------------
    // Charset-aware message rendering
    // ---------------------------------------------------------------

    /**
     * Renders a request to text, decoding the body using the charset declared
     * in Content-Type (falling back to strict UTF-8, GB18030, then Latin-1).
     * Montoya's toString() decodes bodies as ISO-8859-1 when no charset is
     * declared, which turns Chinese UTF-8 / GBK bodies into mojibake.
     */
    private fun renderRequestText(request: HttpRequest): String {
        return try {
            val sb = StringBuilder()
            sb.append(request.method()).append(' ').append(request.path()).append(' ')
                .append(request.httpVersion()).append("\\r\\n")
            request.headers().forEach { sb.append(it.name()).append(": ").append(it.value()).append("\\r\\n") }
            sb.append("\\r\\n")
            sb.append(decodeBodyText(request.body().getBytes(), request.headerValue("Content-Type"), null))
            sb.toString()
        } catch (_: Exception) {
            try { request.toString() } catch (_: Exception) { "" }
        }
    }

    /**
     * Renders a response to text with the body decoded per Content-Type charset.
     * Binary payloads (images, archives, PDFs...) are replaced by a short
     * placeholder instead of being rendered as garbage characters.
     */
    private fun renderResponseText(response: HttpResponse): String {
        return try {
            val sb = StringBuilder()
            sb.append(response.httpVersion()).append(' ').append(response.statusCode()).append(' ')
                .append(response.reasonPhrase()).append("\\r\\n")
            response.headers().forEach { sb.append(it.name()).append(": ").append(it.value()).append("\\r\\n") }
            sb.append("\\r\\n")
            sb.append(
                decodeBodyText(
                    response.body().getBytes(),
                    response.headerValue("Content-Type"),
                    response.mimeType()
                )
            )
            sb.toString()
        } catch (_: Exception) {
            try { response.toString() } catch (_: Exception) { "" }
        }
    }

    private fun decodeBodyText(body: ByteArray, contentType: String?, mimeType: MimeType?): String {
        if (body.isEmpty()) return ""

        val ct = (contentType ?: "").lowercase()
        val imageMime = mimeType?.name?.let { it.startsWith("IMAGE_") && it != "IMAGE_SVG_XML" } ?: false
        val looksBinary = imageMime ||
            (ct.startsWith("image/") && !ct.contains("svg")) ||
            ct.startsWith("audio/") ||
            ct.startsWith("video/") ||
            ct.startsWith("font/") ||
            ct.contains("application/octet-stream") ||
            ct.contains("application/pdf") ||
            ct.contains("application/zip") ||
            ct.contains("application/x-rar") ||
            ct.contains("application/x-7z") ||
            ct.contains("application/x-protobuf") ||
            ct.contains("application/x-msgpack")
        if (looksBinary) {
            return "[二进制内容 ${body.size} 字节，已省略；可在 Burp 对应请求中查看原始字节]"
        }

        val declared = Regex("charset\\\\s*=\\\\s*([^;\\\\s]+)", RegexOption.IGNORE_CASE)
            .find(ct)?.groupValues?.get(1)?.trim()
        val declaredCharset = declared?.let { charsetOf(it) }
        if (declaredCharset != null) {
            return try {
                String(body, declaredCharset)
            } catch (_: Exception) {
                String(body, Charsets.ISO_8859_1)
            }
        }

        // No charset declared: prefer strict UTF-8, then GB18030, then Latin-1
        return try {
            strictDecode(body, Charsets.UTF_8)
        } catch (_: Exception) {
            try {
                strictDecode(body, java.nio.charset.Charset.forName("GB18030"))
            } catch (_: Exception) {
                String(body, Charsets.ISO_8859_1)
            }
        }
    }

    private fun charsetOf(name: String): java.nio.charset.Charset? {
        val n = name.trim().trim('"', '\\'').lowercase()
        return try {
            when (n) {
                "utf8", "utf-8" -> Charsets.UTF_8
                "gbk", "gb2312", "gb18030", "x-gbk" -> java.nio.charset.Charset.forName("GB18030")
                else -> java.nio.charset.Charset.forName(n)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun strictDecode(bytes: ByteArray, charset: java.nio.charset.Charset): String {
        val decoder = charset.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        return decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    }

'''

anchor = '''    /**
     * Serializes a [ProxyHttpRequestResponse] to a [JsonObject].
     */
    private fun serializeHistoryItem('''
if s.count(anchor) != 1:
    print("FAIL anchor count", s.count(anchor)); sys.exit(1)
s = s.replace(anchor, helpers + anchor)

pairs = [
    ('put("request", item.request().toString())',
     'put("request", renderRequestText(item.request()))'),
    ('val respStr = item.response().toString()',
     'val respStr = renderResponseText(item.response())'),
]
for old, new in pairs:
    if s.count(old) != 1:
        print("FAIL", old, s.count(old)); sys.exit(1)
    s = s.replace(old, new)

io.open(P, "w", encoding="utf-8", newline="\n").write(s)
print("ProxyBridge charset rendering patched")
