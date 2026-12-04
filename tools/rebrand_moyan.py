# -*- coding: utf-8 -*-
"""Rebrand BurpMCP-Ultra -> MoyanMCP (沫颜 MCP) and wire the new UI tab."""
import io
import os
import re
import sys

ROOT = "."
KT = os.path.join(ROOT, "src", "main", "kotlin")


def walk_files(base):
    for dirpath, _, names in os.walk(base):
        for n in names:
            yield os.path.join(dirpath, n)


# 1) remove old UI tab, rename extension class file
old_ui = os.path.join(KT, "com", "burpmcp", "ultra", "ui", "BurpMcpUltraTab.kt")
if os.path.exists(old_ui):
    os.remove(old_ui)
    print("[OK] removed old UI tab")

old_ext = os.path.join(KT, "com", "burpmcp", "ultra", "core", "BurpMcpUltraExtension.kt")
new_ext = os.path.join(KT, "com", "burpmcp", "ultra", "core", "MoyanMcpExtension.kt")
if os.path.exists(old_ext):
    os.rename(old_ext, new_ext)
    print("[OK] renamed extension file")

# 2) global string replacements in Kotlin sources + resources
REPLACEMENTS = [
    ("BurpMcpUltraTab", "MoyanMcpTab"),
    ("BurpMcpUltraExtension", "MoyanMcpExtension"),
    ("BurpMCP-Ultra", "MoyanMCP"),
    ("burpmcp-ultra", "moyan-mcp"),
    ("MoyanMCP v2.0.1", "MoyanMCP v1.0.0"),
    ("Dashboard v2.0", "Dashboard v1.0"),
    ("version = \"2.0.1\"", "version = \"1.0.0\""),
    ("v2.0.1 · 2025.1 兼容版", "v1.0.0 · Moyan Build"),
]

changed = 0
for base in (KT, os.path.join(ROOT, "src", "main", "resources")):
    for path in walk_files(base):
        if not (path.endswith(".kt") or path.endswith(".html")):
            continue
        s = io.open(path, encoding="utf-8").read()
        orig = s
        for old, new in REPLACEMENTS:
            s = s.replace(old, new)
        if s != orig:
            io.open(path, "w", encoding="utf-8", newline="\n").write(s)
            changed += 1
            print("[OK] rebranded", os.path.relpath(path))
print("files changed:", changed)

# 3) dashboard h1 add brand suffix
html_path = os.path.join(ROOT, "src", "main", "resources", "burpmcp", "dashboard.html")
s = io.open(html_path, encoding="utf-8").read()
s = s.replace(
    '<h1>MoyanMCP <em>Mission Control</em></h1>',
    '<h1>MoyanMCP <em>Mission Control</em><span style="color:var(--mut);font-weight:400;font-size:12px;margin-left:8px">沫颜</span></h1>',
)
io.open(html_path, "w", encoding="utf-8", newline="\n").write(s)
print("[OK] dashboard h1 branded")

# 4) build.gradle rebrand
bg = os.path.join(ROOT, "build.gradle.kts")
s = io.open(bg, encoding="utf-8").read()
s = s.replace('group = "com.v0rt3x.burpmcp"', 'group = "com.moyan.mcp"')
s = s.replace('version = "2.0.1"', 'version = "1.0.0"')
s = s.replace('archiveBaseName.set("burpmcp-ultra")', 'archiveBaseName.set("MoyanMCP")')
s = s.replace('rename { "burpmcp-ultra.jar" }', 'rename { "MoyanMCP.jar" }')
io.open(bg, "w", encoding="utf-8", newline="\n").write(s)
print("[OK] build.gradle rebranded")
