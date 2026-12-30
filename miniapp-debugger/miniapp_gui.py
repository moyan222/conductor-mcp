#!/usr/bin/env python3
"""MiniApp Debugger - standalone GUI for the First debug engine.

Only wraps DebugEngine.start()/stop(): 9421 debug server, 62000 CDP proxy,
Frida injection into WeChatAppEx.exe. No First GUI required.
"""
import asyncio
import html
import math
import sys
import threading
import traceback
from datetime import datetime
from pathlib import Path

from PySide6.QtCore import Qt, QTimer, Signal, QRectF
from PySide6.QtGui import QColor, QFont, QPainter, QPen, QIntValidator
from PySide6.QtWidgets import (
    QApplication, QFrame, QHBoxLayout, QLabel, QLineEdit, QMainWindow,
    QMessageBox, QPushButton, QTextEdit, QVBoxLayout, QWidget,
)

BASE = Path(__file__).resolve().parent
sys.path.insert(0, str(BASE))

from src.cli import CliOptions          # noqa: E402
from src.engine import DebugEngine      # noqa: E402
from src.logger import Logger           # noqa: E402

APP_NAME = "MiniApp Debugger"
APP_SUB = "小程序调试器 · Frida + CDP"
APP_AUTHOR = "沫颜"
DEFAULT_CDP = 62000


class RadarLogo(QWidget):
    """Small animated radar mark for the header."""

    def __init__(self, size=44, parent=None):
        super().__init__(parent)
        self.setFixedSize(size, size)
        self._angle = 0
        self._timer = QTimer(self)
        self._timer.timeout.connect(self._tick)
        self._timer.start(50)

    def _tick(self):
        self._angle = (self._angle + 7) % 360
        self.update()

    def paintEvent(self, _event):
        p = QPainter(self)
        p.setRenderHint(QPainter.Antialiasing)
        s = min(self.width(), self.height())
        cx = cy = s / 2.0
        r = s / 2.0 - 3

        p.setPen(QPen(QColor("#1E3A8A"), 1.5))
        p.setBrush(QColor("#0F172A"))
        p.drawEllipse(QRectF(3, 3, s - 6, s - 6))

        p.setBrush(Qt.NoBrush)
        for frac, alpha in ((0.42, 90), (0.68, 65), (0.9, 45)):
            c = QColor("#38BDF8")
            c.setAlpha(alpha)
            p.setPen(QPen(c, 1))
            p.drawEllipse(QRectF(cx - r * frac, cy - r * frac, r * frac * 2, r * frac * 2))

        c = QColor("#38BDF8")
        c.setAlpha(110)
        p.setPen(QPen(c, 1))
        for i in range(0, 360, 30):
            a = math.radians(i)
            x1 = cx + math.cos(a) * r * 0.72
            y1 = cy + math.sin(a) * r * 0.72
            x2 = cx + math.cos(a) * r * 0.9
            y2 = cy + math.sin(a) * r * 0.9
            p.drawLine(int(x1), int(y1), int(x2), int(y2))

        a = math.radians(self._angle)
        gx = cx + math.cos(a) * r * 0.92
        gy = cy + math.sin(a) * r * 0.92
        p.setPen(QPen(QColor("#22D3EE"), 2.2))
        p.drawLine(int(cx), int(cy), int(gx), int(gy))

        for delta, color in ((0, "#22D3EE"), (180, "#A78BFA")):
            a2 = math.radians(self._angle + delta)
            ox = cx + math.cos(a2) * r * 0.42
            oy = cy + math.sin(a2) * r * 0.42
            p.setPen(Qt.NoPen)
            p.setBrush(QColor(color))
            p.drawEllipse(QRectF(ox - 3, oy - 3, 6, 6))

        p.setPen(Qt.NoPen)
        p.setBrush(QColor("#E0F2FE"))
        p.drawEllipse(QRectF(cx - 2.5, cy - 2.5, 5, 5))


class MiniAppDebugger(QMainWindow):
    log_signal = Signal(str, str)
    status_signal = Signal(dict)
    start_failed = Signal(str)
    stop_done_signal = Signal()

    def __init__(self):
        super().__init__()
        self.setWindowTitle(f"{APP_NAME} · by {APP_AUTHOR}")
        self.resize(980, 720)
        self.setMinimumSize(860, 620)

        self._engine = None
        self._loop = None
        self._loop_thread = None
        self._running = False
        self._stopping = False
        self._close_requested = False

        self.log_signal.connect(self._append_log)
        self.status_signal.connect(self._update_status)
        self.start_failed.connect(self._on_start_failed)
        self.stop_done_signal.connect(self._finalize_stop)

        self._build_ui()
        self._set_status({})
        self._append_log("info", "就绪。点击「启动调试」后再打开小程序。")

    # ── UI ──────────────────────────────────────────────────────────

    def _build_ui(self):
        root = QWidget()
        self.setCentralWidget(root)
        root.setObjectName("root")
        lay = QVBoxLayout(root)
        lay.setContentsMargins(24, 20, 24, 18)
        lay.setSpacing(12)

        lay.addWidget(self._build_header())
        lay.addWidget(self._build_control_card())
        lay.addWidget(self._build_status_card())
        lay.addWidget(self._build_devtools_card())
        lay.addWidget(self._build_log_card(), 1)
        lay.addWidget(self._build_hint())

        self.setStyleSheet("""
            QWidget#root { background: #F4F6FA; }
            QLabel { color: #0F172A; font-family: "Microsoft YaHei UI"; }
            QFrame#card {
                background: #FFFFFF;
                border: 1px solid #DDE3EC;
                border-radius: 10px;
            }
            QLineEdit {
                background: #FFFFFF;
                border: 1px solid #CBD5E1;
                border-radius: 6px;
                padding: 6px 8px;
                color: #0F172A;
                font-family: "Consolas";
                font-size: 13px;
                font-weight: 700;
            }
            QLineEdit:focus { border: 1px solid #2563EB; }
            QPushButton {
                border-radius: 6px;
                padding: 8px 18px;
                font-family: "Microsoft YaHei UI";
                font-weight: 700;
                font-size: 12px;
            }
            QPushButton#start {
                background: #2563EB; color: #FFFFFF; border: 0;
            }
            QPushButton#start:hover { background: #1D4ED8; }
            QPushButton#start:disabled { background: #BFDBFE; color: #EFF6FF; }
            QPushButton#stop {
                background: #FFFFFF; color: #DC2626;
                border: 1px solid #FCA5A5;
            }
            QPushButton#stop:hover { background: #FEF2F2; }
            QPushButton#stop:disabled { color: #94A3B8; border-color: #E2E8F0; }
            QPushButton#ghost {
                background: #F1F5F9; color: #334155; border: 1px solid #DDE3EC;
                padding: 5px 12px;
            }
            QPushButton#ghost:hover { background: #E2E8F0; }
            QTextEdit#log {
                background: #0B1220; color: #E2E8F0;
                border: 0; border-radius: 8px; padding: 10px;
                font-family: "Consolas"; font-size: 12px;
            }
        """)

    def _build_header(self):
        bar = QWidget()
        h = QHBoxLayout(bar)
        h.setContentsMargins(0, 0, 0, 2)
        h.setSpacing(12)

        h.addWidget(RadarLogo(46))

        titles = QVBoxLayout()
        titles.setSpacing(0)
        t = QLabel(APP_NAME)
        t.setFont(QFont("Microsoft YaHei UI", 17, QFont.Bold))
        t.setStyleSheet("color:#0F172A;")
        s = QLabel(APP_SUB)
        s.setFont(QFont("Microsoft YaHei UI", 9))
        s.setStyleSheet("color:#64748B;")
        titles.addWidget(t)
        titles.addWidget(s)
        h.addLayout(titles)

        chip = QLabel("LOCAL · 127.0.0.1")
        chip.setFont(QFont("Microsoft YaHei UI", 9, QFont.Bold))
        chip.setStyleSheet(
            "background:#F1F5F9;color:#475569;border:1px solid #DDE3EC;"
            "border-radius:11px;padding:4px 10px;")
        h.addWidget(chip)

        h.addStretch()
        self.header_state = QLabel("未启动")
        self.header_state.setFont(QFont("Microsoft YaHei UI", 10, QFont.Bold))
        self.header_state.setStyleSheet(
            "background:#F1F5F9;color:#64748B;border:1px solid #DDE3EC;"
            "border-radius:11px;padding:4px 12px;")
        h.addWidget(self.header_state)
        return bar

    def _card(self):
        f = QFrame()
        f.setObjectName("card")
        return f

    def _build_control_card(self):
        card = self._card()
        v = QVBoxLayout(card)
        v.setContentsMargins(18, 14, 18, 14)
        v.setSpacing(10)

        row = QHBoxLayout()
        row.setSpacing(10)
        lab = QLabel("CDP 端口")
        lab.setFont(QFont("Microsoft YaHei UI", 10, QFont.Bold))
        row.addWidget(lab)

        self.port_edit = QLineEdit(str(DEFAULT_CDP))
        self.port_edit.setFixedWidth(120)
        self.port_edit.setValidator(QIntValidator(1, 65535, self))
        self.port_edit.setAlignment(Qt.AlignCenter)
        row.addWidget(self.port_edit)

        self.start_btn = QPushButton("▶  启动调试")
        self.start_btn.setObjectName("start")
        self.start_btn.clicked.connect(self._do_start)
        row.addWidget(self.start_btn)

        self.stop_btn = QPushButton("■  停止")
        self.stop_btn.setObjectName("stop")
        self.stop_btn.clicked.connect(self._do_stop)
        self.stop_btn.setEnabled(False)
        row.addWidget(self.stop_btn)

        row.addStretch()
        hint = QLabel("先启动调试，再打开小程序")
        hint.setStyleSheet("color:#64748B;font-size:11px;")
        row.addWidget(hint)
        v.addLayout(row)

        self.state_label = QLabel("等待启动")
        self.state_label.setStyleSheet("color:#64748B;font-size:11px;")
        v.addWidget(self.state_label)
        return card

    def _build_status_card(self):
        card = self._card()
        h = QHBoxLayout(card)
        h.setContentsMargins(18, 12, 18, 12)
        h.setSpacing(24)

        self.dots = {}
        for key, name in (("frida", "Frida"), ("miniapp", "小程序"), ("devtools", "DevTools")):
            item = QWidget()
            ih = QHBoxLayout(item)
            ih.setContentsMargins(0, 0, 0, 0)
            ih.setSpacing(8)
            dot = QLabel()
            dot.setFixedSize(10, 10)
            ih.addWidget(dot)
            text = QLabel(f"{name}: 未连接")
            text.setFont(QFont("Microsoft YaHei UI", 10, QFont.Bold))
            ih.addWidget(text)
            self.dots[key] = (dot, text, name)
            h.addWidget(item)

        h.addStretch()
        self.endpoint_label = QLabel("9421 / 62000")
        self.endpoint_label.setStyleSheet("color:#94A3B8;font-size:11px;")
        h.addWidget(self.endpoint_label)
        return card

    def _build_devtools_card(self):
        card = self._card()
        v = QVBoxLayout(card)
        v.setContentsMargins(18, 12, 18, 12)
        v.setSpacing(8)

        top = QHBoxLayout()
        lab = QLabel("DevTools 地址")
        lab.setFont(QFont("Microsoft YaHei UI", 10, QFont.Bold))
        top.addWidget(lab)
        top.addStretch()
        self.copy_btn = QPushButton("复制地址")
        self.copy_btn.setObjectName("ghost")
        self.copy_btn.clicked.connect(self._copy_devtools)
        self.copy_btn.setEnabled(False)
        top.addWidget(self.copy_btn)
        v.addLayout(top)

        self.url_label = QLabel("启动后生成")
        self.url_label.setTextInteractionFlags(Qt.TextSelectableByMouse)
        self.url_label.setWordWrap(True)
        self.url_label.setStyleSheet(
            "background:#F8FAFC;border:1px solid #E2E8F0;border-radius:6px;"
            "padding:8px 10px;color:#334155;font-family:Consolas;font-size:11px;")
        v.addWidget(self.url_label)
        return card

    def _build_log_card(self):
        card = self._card()
        v = QVBoxLayout(card)
        v.setContentsMargins(14, 12, 14, 12)
        v.setSpacing(8)

        top = QHBoxLayout()
        lab = QLabel("运行日志")
        lab.setFont(QFont("Microsoft YaHei UI", 10, QFont.Bold))
        top.addWidget(lab)
        top.addStretch()
        clear = QPushButton("清空")
        clear.setObjectName("ghost")
        clear.clicked.connect(lambda: self.log_view.clear())
        top.addWidget(clear)
        v.addLayout(top)

        self.log_view = QTextEdit()
        self.log_view.setObjectName("log")
        self.log_view.setReadOnly(True)
        self.log_view.setMinimumHeight(230)
        v.addWidget(self.log_view, 1)
        return card

    def _build_hint(self):
        lab = QLabel(
            "<b>使用顺序</b>：1. 点击「启动调试」 → 2. 打开目标小程序 → "
            "3. 复制 DevTools 地址并在 Chrome 打开<br>"
            "<span style='color:#64748B'>Frida 注入失败时，检查 "
            "<code>frida/config/win/addresses.&lt;WMPF版本&gt;.json</code> 是否存在；"
            "同一时间只允许一个 CDP 客户端。</span><br>"
            "<span style='color:#94A3B8'>作者：沫颜 · 调试引擎基于 First</span>")
        lab.setWordWrap(True)
        lab.setStyleSheet("color:#475569;font-size:11px;background:transparent;")
        return lab

    # ── Engine lifecycle ────────────────────────────────────────────

    def _do_start(self):
        if self._running:
            return
        try:
            port = int(self.port_edit.text().strip())
            if not (1 <= port <= 65535):
                raise ValueError
        except ValueError:
            QMessageBox.warning(self, APP_NAME, "CDP 端口必须是 1-65535 的数字。")
            return

        self._running = True
        self._stopping = False
        self._set_running_ui(True)
        url = f"devtools://devtools/bundled/inspector.html?ws=127.0.0.1:{port}"
        self.url_label.setText(url)
        self.endpoint_label.setText(f"9421 / {port}")
        self._append_log("info", f"启动调试：CDP 端口 {port}")
        self._append_log("info", f"DevTools: {url}")

        opts = CliOptions(cdp_port=port, debug_main=False, debug_frida=False,
                          scripts_dir="", script_files=[])
        logger = Logger(opts)
        logger.set_output_callback(lambda lv, tx: self.log_signal.emit(lv, tx))

        self._engine = DebugEngine(opts, logger)
        self._engine.on_status_change(lambda s: self.status_signal.emit(dict(s)))
        self._loop = asyncio.new_event_loop()
        self._loop_thread = threading.Thread(target=self._run_loop, daemon=True)
        self._loop_thread.start()
        fut = asyncio.run_coroutine_threadsafe(self._engine.start(), self._loop)
        fut.add_done_callback(self._on_start_done)

    def _run_loop(self):
        asyncio.set_event_loop(self._loop)
        self._loop.run_forever()

    def _on_start_done(self, fut):
        try:
            fut.result()
            self.log_signal.emit("info", "启动完成，等待小程序连接…")
        except Exception as exc:
            self.start_failed.emit(str(exc))

    def _on_start_failed(self, msg):
        self._append_log("error", f"启动失败：{msg}")
        self.state_label.setText("启动失败，查看日志")
        self._do_stop()

    def _do_stop(self):
        if not self._running or self._stopping:
            return
        self._stopping = True
        self._running = False
        self.start_btn.setEnabled(False)
        self.stop_btn.setEnabled(False)
        self.header_state.setText("正在停止")
        self.header_state.setStyleSheet(
            "background:#FEF3C7;color:#92400E;border:1px solid #FDE68A;"
            "border-radius:11px;padding:4px 12px;")
        self._append_log("info", "正在停止调试…")

        if self._engine and self._loop and self._loop.is_running():
            fut = asyncio.run_coroutine_threadsafe(self._engine.stop(), self._loop)
            fut.add_done_callback(self._on_stop_done)
        else:
            if self._loop:
                try:
                    self._loop.call_soon_threadsafe(self._loop.stop)
                except Exception:
                    pass
            self._finalize_stop()

    def _on_stop_done(self, fut):
        try:
            fut.result()
        except Exception:
            pass
        try:
            self._loop.call_soon_threadsafe(self._loop.stop)
        except Exception:
            pass
        # 回调在 asyncio 线程里跑，必须用信号切回 GUI 线程
        self.stop_done_signal.emit()

    def _finalize_stop(self):
        if self._loop_thread and self._loop_thread.is_alive():
            self._loop_thread.join(timeout=1.0)
        if self._loop:
            try:
                self._loop.close()
            except Exception:
                pass
        self._engine = None
        self._loop = None
        self._loop_thread = None
        self._stopping = False
        self._set_running_ui(False)
        self._set_status({})
        self.url_label.setText("启动后生成")
        self.copy_btn.setEnabled(False)
        self.endpoint_label.setText("9421 / 62000")
        self._append_log("info", "已停止")
        if self._close_requested:
            self._close_requested = False
            QTimer.singleShot(0, self.close)

    def _set_running_ui(self, running):
        self.port_edit.setEnabled(not running)
        self.start_btn.setEnabled(not running)
        self.stop_btn.setEnabled(running)
        self.copy_btn.setEnabled(running)
        if running:
            self.start_btn.setText("●  调试中")
            self.state_label.setText("运行中 · 等待小程序连接")
            self.state_label.setStyleSheet("color:#059669;font-size:11px;font-weight:700;")
            self.header_state.setText("运行中")
            self.header_state.setStyleSheet(
                "background:#ECFDF5;color:#047857;border:1px solid #A7F3D0;"
                "border-radius:11px;padding:4px 12px;")
        else:
            self.start_btn.setText("▶  启动调试")
            self.state_label.setText("等待启动")
            self.state_label.setStyleSheet("color:#64748B;font-size:11px;")
            self.header_state.setText("未启动")
            self.header_state.setStyleSheet(
                "background:#F1F5F9;color:#64748B;border:1px solid #DDE3EC;"
                "border-radius:11px;padding:4px 12px;")

    # ── Status / log ────────────────────────────────────────────────

    def _set_status(self, status):
        for key, (dot, text, name) in self.dots.items():
            on = bool(status.get(key)) if status else False
            dot.setStyleSheet(
                "background:%s;border-radius:5px;" % ("#059669" if on else "#CBD5E1"))
            text.setText(f"{name}: {'已连接' if on else '未连接'}")
            text.setStyleSheet(
                f"color:{'#047857' if on else '#64748B'};"
                "font-family:'Microsoft YaHei UI';font-weight:700;font-size:10pt;")

    def _update_status(self, status):
        self._set_status(status)
        if status.get("frida") and status.get("miniapp"):
            self.state_label.setText("Frida 已注入 · 小程序已连接")
            self.state_label.setStyleSheet("color:#059669;font-size:11px;font-weight:700;")

    def _append_log(self, level, text):
        ts = datetime.now().strftime("%H:%M:%S")
        color = {
            "error": "#F87171",
            "info": "#93C5FD",
            "debug": "#94A3B8",
            "frida": "#C4B5FD",
        }.get(level, "#E2E8F0")
        safe = html.escape(str(text))
        self.log_view.append(
            f'<span style="color:#64748B">[{ts}]</span> '
            f'<span style="color:{color}">{safe}</span>')

    def _copy_devtools(self):
        url = self.url_label.text().strip()
        if url and url != "启动后生成":
            QApplication.clipboard().setText(url)
            self._append_log("info", "DevTools 地址已复制到剪贴板")

    # ── Close ───────────────────────────────────────────────────────

    def closeEvent(self, event):
        if self._running or self._stopping:
            self._close_requested = True
            if not self._stopping:
                self._do_stop()
            event.ignore()
            return
        event.accept()


def _install_excepthook():
    def hook(exc_type, exc, tb):
        text = "".join(traceback.format_exception(exc_type, exc, tb))
        try:
            (BASE / "miniapp_error.log").write_text(text, encoding="utf-8")
        except Exception:
            pass
        QMessageBox.critical(None, APP_NAME, text[-3000:])
    sys.excepthook = hook


def main():
    app = QApplication(sys.argv)
    app.setApplicationName(APP_NAME)
    app.setStyle("Fusion")
    app.setFont(QFont("Microsoft YaHei UI", 10))
    _install_excepthook()
    win = MiniAppDebugger()
    win.show()
    sys.exit(app.exec())


if __name__ == "__main__":
    main()
