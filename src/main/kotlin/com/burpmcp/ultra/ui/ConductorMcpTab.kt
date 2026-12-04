package com.burpmcp.ultra.ui

import burp.api.montoya.MontoyaApi
import com.burpmcp.ultra.bridge.MiniAppBridge
import com.burpmcp.ultra.bridge.MiniAppFormat
import com.burpmcp.ultra.core.BuildInfo
import com.burpmcp.ultra.events.EventBus
import com.burpmcp.ultra.state.StateManager
import com.burpmcp.ultra.transport.McpServerManager
import java.awt.*
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.io.File
import java.net.URI
import java.text.NumberFormat
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.swing.*
import javax.swing.border.EmptyBorder
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.filechooser.FileNameExtensionFilter
import javax.swing.table.DefaultTableCellRenderer
import javax.swing.table.DefaultTableModel
import javax.swing.table.TableRowSorter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

// ---------- palette & fonts (file-private) ----------
private val NUMBER_FORMAT: NumberFormat = NumberFormat.getIntegerInstance()
private val TS_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")

private val BG = Color(0xF4, 0xF6, 0xFA)
private val BG2 = Color(0xFF, 0xFF, 0xFF)
private val CARD = Color(0xFF, 0xFF, 0xFF)
private val CARD_HI = Color(0xEE, 0xF2, 0xF7)
private val BORDER = Color(0xDD, 0xE3, 0xEC)
private val TX = Color(0x0F, 0x17, 0x2A)
private val TX2 = Color(0x33, 0x41, 0x55)
private val MUT = Color(0x64, 0x74, 0x8B)
private val CYAN = Color(0x08, 0x91, 0xB2)
private val BLUE = Color(0x25, 0x63, 0xEB)
private val VIOLET = Color(0x7C, 0x3A, 0xED)
private val GREEN = Color(0x05, 0x96, 0x69)
private val ORANGE = Color(0xD9, 0x77, 0x06)
private val RED = Color(0xDC, 0x26, 0x26)

private val UI = Font(Font.DIALOG, Font.BOLD, 12)
private val UI_B = Font(Font.DIALOG, Font.BOLD, 12)
private val SMALL = Font(Font.DIALOG, Font.BOLD, 10)
private val SMALL_B = Font(Font.DIALOG, Font.BOLD, 10)
private val MONO = Font(Font.MONOSPACED, Font.BOLD, 11)
private val MONO_S = Font(Font.MONOSPACED, Font.BOLD, 10)
private val TITLE_FONT = Font(Font.DIALOG, Font.BOLD, 16)
private val BIG_FONT = Font(Font.DIALOG, Font.BOLD, 20)

private data class FeedRow(val time: String, val level: String, val message: String)

private fun levelColor(level: String): Color = when (level) {
    "ERROR" -> RED
    "WARN" -> ORANGE
    "EVENT" -> VIOLET
    "DEBUG" -> MUT
    else -> BLUE
}

/**
 * ConductorMCP — Conductor Deck.
 *
 * A full re-imagining of the extension tab: a left navigation rail with five
 * pages (Overview / Endpoints / Tools / Logs / About) instead of the stock
 * vertical card stack. Functionality is unchanged: server start/stop/restart,
 * editable ports, endpoint copy/open, MCP client config copy, live event
 * subscription, activity log with CSV export, and periodic statistics.
 */
class ConductorMcpTab(
    private val api: MontoyaApi,
    private val serverManager: McpServerManager,
    private val eventBus: EventBus,
    private val stateManager: StateManager
) {
    companion object {
        const val MAX_LOG_ROWS = 5000
        const val REFRESH_INTERVAL_MS = 1000
        const val AVAILABLE_TOOLS = 137
    }

    // ── Statistics ───────────────────────────────────────────────────────────
    private val totalToolCalls = AtomicLong(0)
    private val totalErrors = AtomicLong(0)
    private val totalEvents = AtomicLong(0)
    private val perToolCounts = ConcurrentHashMap<String, AtomicLong>()
    private var serverStartTime: Long = System.currentTimeMillis()
    private var serverRunning: Boolean = true

    // ── State & top-level components ─────────────────────────────────────────
    private val mainPanel = JPanel(BorderLayout())
    private val contentCards = JPanel(CardLayout())
    private val navItems = mutableListOf<NavItem>()

    private val ssePortField = JTextField("9876", 4)
    private val httpPortField = JTextField("9877", 4)

    private val headerDot = PulseDot(GREEN)
    private val heroDot = PulseDot(GREEN)
    private val headerLogo = LogoMark(28)
    private val aboutLogo = LogoMark(36)
    private val statusText = JLabel("运行中")
    private val heroTitle = JLabel("MCP 服务运行中")
    private val heroSub = JLabel("")
    private val uptimeLabel = JLabel("00:00:00")
    private val navStatLabel = JLabel("调用 0 · 错误 0")

    private val mCalls = metricValue("0")
    private val mEvents = metricValue("0")
    private val mErrors = metricValue("0")
    private val mConn = metricValue("0")

    private val tAvail = metricValue(AVAILABLE_TOOLS.toString())
    private val tUsed = metricValue("0")
    private val tCalls = metricValue("0")
    private val tConn = metricValue("0")

    // ── Buttons ──────────────────────────────────────────────────────────────
    private val startButton = brandButton("启动", latchColor = GREEN)
    private val stopButton = brandButton("停止", latchColor = RED)
    private val restartButton = brandButton("重启")
    private val clearButton = brandButton("清空")
    private val exportButton = brandButton("导出 CSV")
    private val copyConfigQuick = brandButton("复制 MCP 配置", primary = true)
    private val openDashboardButton = brandButton("打开看板")
    private val restartQuickButton = brandButton("重启服务")
    private val exportQuickButton = brandButton("导出日志")
    private val copyConfigButton = brandButton("复制", primary = true)

    // ── Log model / table ────────────────────────────────────────────────────
    private val logTableModel = object : DefaultTableModel(
        arrayOf("时间", "级别", "分类", "内容"), 0
    ) {
        override fun isCellEditable(row: Int, column: Int): Boolean = false
    }
    private val logTable = JTable(logTableModel)
    private val logScrollPane = JScrollPane(logTable)
    private val logSorter = TableRowSorter<DefaultTableModel>(logTableModel)
    private val autoScrollCheckBox = JCheckBox("自动滚动", true)

    private val searchField = JTextField(14)
    private var levelFilter: String? = null
    private var searchText: String = ""

    // ── Live widgets ─────────────────────────────────────────────────────────
    private val feedPanel = FeedPanel(BG2)
    private val hotBars = BarListPanel()
    private val hotBarsPage = BarListPanel()
    private val miniAppOutput = JTextArea()
    private val miniAppNetEntries = mutableListOf<JsonElement>()
    private val miniAppActionButtons = mutableListOf<BrandButton>()
    private var bridgeProcess: Process? = null
    private var lastFeedSignature = ""
    private var lastHotSignature = ""

    private val refreshTimer: Timer
    private var eventSubscriptionId: String? = null

    private val mcpConfigJson: String = """
{
  "mcpServers": {
    "conductor": {
      "type": "sse",
      "url": "http://127.0.0.1:9876/"
    }
  }
}
""".trimIndent()

    init {
        buildUI()
        wireActions()
        wireLogSearch()
        wireEventBusSubscription()

        refreshTimer = Timer(REFRESH_INTERVAL_MS) { refreshPeriodicState() }
        refreshTimer.isRepeats = true
        refreshTimer.start()

        log("INFO", "System", "Conductor Deck 已就绪 · 左侧导航切换页面")
    }

    fun getComponent(): Component = mainPanel

    // ── Public logging API (unchanged contract) ──────────────────────────────
    fun log(level: String, category: String, message: String) {
        val timestamp = LocalDateTime.now().format(TS_FMT)
        SwingUtilities.invokeLater {
            while (logTableModel.rowCount >= MAX_LOG_ROWS) {
                logTableModel.removeRow(0)
            }
            logTableModel.addRow(arrayOf(timestamp, level, category, message))
            if (autoScrollCheckBox.isSelected) {
                val last = logTableModel.rowCount - 1
                if (last >= 0) {
                    val viewRow = logTable.convertRowIndexToView(last)
                    if (viewRow >= 0) {
                        logTable.scrollRectToVisible(logTable.getCellRect(viewRow, 0, true))
                    }
                }
            }
        }
    }

    fun logToolCall(toolName: String, detail: String = "") {
        totalToolCalls.incrementAndGet()
        perToolCounts.computeIfAbsent(toolName) { AtomicLong(0) }.incrementAndGet()
        val msg = if (detail.isNotEmpty()) "Tool called: $toolName ($detail)" else "Tool called: $toolName"
        log("INFO", "Tool", msg)
    }

    fun logError(category: String, message: String) {
        totalErrors.incrementAndGet()
        log("ERROR", category, message)
    }

    fun logEvent(eventType: String, detail: String) {
        totalEvents.incrementAndGet()
        log("EVENT", eventType, detail)
    }

    fun dispose() {
        refreshTimer.stop()
        eventSubscriptionId?.let { eventBus.unsubscribe(it) }
        headerDot.dispose()
        heroDot.dispose()
        headerLogo.dispose()
        aboutLogo.dispose()
        bridgeProcess?.destroy()
        bridgeProcess = null
    }

    // ── UI construction ──────────────────────────────────────────────────────
    private fun buildUI() {
        mainPanel.background = BG
        mainPanel.preferredSize = Dimension(920, 640)
        mainPanel.minimumSize = Dimension(0, 0)

        mainPanel.add(buildHeader(), BorderLayout.NORTH)

        val body = JPanel(BorderLayout())
        body.background = BG
        body.add(buildNavRail(), BorderLayout.WEST)

        val right = JPanel(BorderLayout())
        right.background = BG
        right.minimumSize = Dimension(0, 0)
        right.add(buildControlStrip(), BorderLayout.NORTH)

        contentCards.background = BG
        contentCards.minimumSize = Dimension(0, 0)
        contentCards.add(buildOverviewPage(), "overview")
        contentCards.add(buildEndpointsPage(), "endpoints")
        contentCards.add(buildToolsPage(), "tools")
        contentCards.add(buildLogsPage(), "logs")
        contentCards.add(buildMiniAppPage(), "miniapp")
        contentCards.add(buildAboutPage(), "about")
        right.add(contentCards, BorderLayout.CENTER)

        body.add(right, BorderLayout.CENTER)
        mainPanel.add(body, BorderLayout.CENTER)
        showPage("overview")
    }

    private fun buildHeader(): JPanel {
        val header = object : JPanel(BorderLayout()) {
            override fun paintComponent(g: Graphics) {
                val g2 = g.create() as Graphics2D
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.color = Color(0xFF, 0xFF, 0xFF)
                g2.fillRect(0, 0, width, height)
                g2.paint = GradientPaint(
                    0f, 0f, Color(0xC7, 0xE9, 0xF2),
                    width.toFloat(), 0f, Color(0xE9, 0xDD, 0xFB)
                )
                g2.fillRect(0, height - 2, width, 2)
                g2.dispose()
            }
        }
        header.isOpaque = false
        header.border = EmptyBorder(12, 16, 10, 16)

        val left = JPanel(FlowLayout(FlowLayout.LEFT, 10, 2))
        left.isOpaque = false
        left.add(headerLogo)

        val titles = JPanel()
        titles.layout = BoxLayout(titles, BoxLayout.Y_AXIS)
        titles.isOpaque = false
        val name = JLabel(BuildInfo.NAME)
        name.font = TITLE_FONT
        name.foreground = TX
        val subtitle = JLabel("MCP Conductor Deck · 指挥台")
        subtitle.font = SMALL
        subtitle.foreground = TX2
        titles.add(name)
        titles.add(subtitle)
        left.add(titles)
        left.add(chipLabel("v" + BuildInfo.VERSION, BLUE, Color(0xEF, 0xF6, 0xFF)))
        left.add(chipLabel("by " + BuildInfo.AUTHOR, TX2, Color(0xF1, 0xF5, 0xF9)))

        val right = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 6))
        right.isOpaque = false
        right.add(headerDot)
        statusText.font = UI_B
        statusText.foreground = GREEN
        right.add(statusText)
        right.add(chipLabel("LOCAL · 127.0.0.1", MUT, Color(0xF1, 0xF5, 0xF9)))

        header.add(left, BorderLayout.WEST)
        header.add(right, BorderLayout.EAST)
        return header
    }

    private fun buildNavRail(): JPanel {
        val rail = JPanel()
        rail.background = BG2
        rail.layout = BoxLayout(rail, BoxLayout.Y_AXIS)
        rail.border = EmptyBorder(14, 10, 12, 10)
        rail.preferredSize = Dimension(172, 0)

        val cap = JLabel("导航")
        cap.font = SMALL_B
        cap.foreground = MUT
        cap.alignmentX = Component.LEFT_ALIGNMENT
        cap.border = EmptyBorder(0, 10, 8, 0)
        rail.add(cap)

        addNav(rail, 0, "overview", "控制台")
        addNav(rail, 1, "endpoints", "接入端点")
        addNav(rail, 2, "tools", "工具热力")
        addNav(rail, 3, "logs", "活动日志")
        addNav(rail, 5, "miniapp", "小程序")
        addNav(rail, 4, "about", "关于")

        rail.add(Box.createVerticalGlue())
        navStatLabel.font = SMALL
        navStatLabel.foreground = MUT
        navStatLabel.alignmentX = Component.LEFT_ALIGNMENT
        navStatLabel.border = EmptyBorder(0, 10, 4, 0)
        rail.add(navStatLabel)

        val foot = JLabel("MCP · 本地服务")
        foot.font = SMALL
        foot.foreground = MUT
        foot.alignmentX = Component.LEFT_ALIGNMENT
        foot.border = EmptyBorder(0, 10, 0, 0)
        rail.add(foot)
        return rail
    }

    private fun addNav(rail: JPanel, icon: Int, key: String, title: String) {
        val item = NavItem(icon, key, title) { showPage(key) }
        navItems.add(item)
        rail.add(item)
        rail.add(Box.createVerticalStrut(4))
    }

    private fun showPage(key: String) {
        (contentCards.layout as CardLayout).show(contentCards, key)
        navItems.forEach { it.selected = it.key == key }
    }

    private fun buildControlStrip(): JPanel {
        val strip = JPanel(BorderLayout())
        strip.background = BG2
        strip.border = BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(0, 0, 1, 0, BORDER),
            EmptyBorder(6, 16, 6, 16)
        )

        val left = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0))
        left.isOpaque = false
        val sseCap = JLabel("SSE")
        sseCap.font = SMALL_B
        sseCap.foreground = MUT
        val httpCap = JLabel("HTTP")
        httpCap.font = SMALL_B
        httpCap.foreground = MUT
        stylePortField(ssePortField)
        stylePortField(httpPortField)
        left.add(sseCap)
        left.add(ssePortField)
        left.add(Box.createHorizontalStrut(4))
        left.add(httpCap)
        left.add(httpPortField)

        val right = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0))
        right.isOpaque = false
        right.add(startButton)
        right.add(stopButton)
        right.add(restartButton)

        startButton.isEnabled = false
        stopButton.isEnabled = true
        restartButton.isEnabled = true
        startButton.latched = true
        stopButton.latched = false

        strip.add(left, BorderLayout.WEST)
        strip.add(right, BorderLayout.EAST)
        return strip
    }

    // ── Overview page ────────────────────────────────────────────────────────
    private fun buildOverviewPage(): JComponent {
        val page = ScrollablePanel(BG)
        page.layout = BoxLayout(page, BoxLayout.Y_AXIS)
        page.border = EmptyBorder(12, 16, 12, 16)

        page.add(fixHeight(buildHero(), 86))
        page.add(Box.createVerticalStrut(10))
        page.add(fixHeight(buildMetricsRow(), 74))
        page.add(Box.createVerticalStrut(10))
        page.add(fixHeight(buildQuickActions(), 40))
        page.add(Box.createVerticalStrut(10))
        page.add(fixHeight(buildOverviewBottom(), 250))
        return scrollable(page)
    }

    private fun buildHero(): JPanel {
        val card = RoundedPanel(CARD, 14)
        card.layout = BorderLayout()
        card.border = EmptyBorder(14, 16, 14, 16)

        val left = JPanel()
        left.layout = BoxLayout(left, BoxLayout.Y_AXIS)
        left.isOpaque = false

        val top = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0))
        top.isOpaque = false
        top.add(heroDot)
        heroTitle.font = Font(Font.DIALOG, Font.BOLD, 15)
        heroTitle.foreground = TX
        top.add(heroTitle)
        top.add(chipLabel("MISSION CONTROL", CYAN, Color(0xE0, 0xF2, 0xFE)))
        top.alignmentX = Component.LEFT_ALIGNMENT
        left.add(top)
        left.add(Box.createVerticalStrut(6))

        heroSub.font = MONO
        heroSub.foreground = TX2
        heroSub.text = "SSE :9876   ·   HTTP :9877   ·   Dashboard :9878"
        heroSub.alignmentX = Component.LEFT_ALIGNMENT
        left.add(heroSub)
        card.add(left, BorderLayout.WEST)

        val right = JPanel()
        right.layout = BoxLayout(right, BoxLayout.Y_AXIS)
        right.isOpaque = false
        val cap = JLabel("运行时长")
        cap.font = SMALL
        cap.foreground = MUT
        cap.alignmentX = Component.RIGHT_ALIGNMENT
        uptimeLabel.font = Font(Font.DIALOG, Font.BOLD, 20)
        uptimeLabel.foreground = CYAN
        uptimeLabel.alignmentX = Component.RIGHT_ALIGNMENT
        right.add(cap)
        right.add(uptimeLabel)
        card.add(right, BorderLayout.EAST)
        return card
    }

    private fun buildMetricsRow(): JPanel {
        val row = JPanel(GridLayout(1, 4, 10, 0))
        row.isOpaque = false
        row.add(metricTile("工具调用", mCalls, BLUE))
        row.add(metricTile("事件", mEvents, VIOLET))
        row.add(metricTile("错误", mErrors, RED))
        row.add(metricTile("活跃连接", mConn, GREEN))
        return row
    }

    private fun metricTile(caption: String, value: JLabel, accent: Color): JPanel {
        val tile = RoundedPanel(CARD, 12)
        tile.layout = BorderLayout()
        tile.border = EmptyBorder(8, 14, 8, 12)

        val stack = JPanel()
        stack.layout = BoxLayout(stack, BoxLayout.Y_AXIS)
        stack.isOpaque = false
        val cap = JLabel(caption)
        cap.font = SMALL
        cap.foreground = TX2
        value.foreground = accent
        stack.add(cap)
        stack.add(value)
        tile.add(stack, BorderLayout.CENTER)
        return tile
    }

    private fun buildQuickActions(): JPanel {
        val row = JPanel(FlowLayout(FlowLayout.LEFT, 8, 2))
        row.isOpaque = false
        val cap = JLabel("快捷操作")
        cap.font = SMALL_B
        cap.foreground = MUT
        row.add(cap)
        row.add(copyConfigQuick)
        row.add(openDashboardButton)
        row.add(restartQuickButton)
        row.add(exportQuickButton)
        return row
    }

    private fun buildOverviewBottom(): JPanel {
        val row = JPanel(GridBagLayout())
        row.isOpaque = false

        val c1 = GridBagConstraints()
        c1.gridx = 0
        c1.gridy = 0
        c1.weightx = 1.0
        c1.weighty = 1.0
        c1.fill = GridBagConstraints.BOTH
        c1.insets = Insets(0, 0, 0, 5)
        row.add(buildHotToolsCard(hotBars, "本次会话 TOP 6"), c1)

        val c2 = GridBagConstraints()
        c2.gridx = 1
        c2.gridy = 0
        c2.weightx = 1.15
        c2.weighty = 1.0
        c2.fill = GridBagConstraints.BOTH
        c2.insets = Insets(0, 5, 0, 0)
        row.add(buildFeedCard(), c2)
        return row
    }

    private fun buildHotToolsCard(bars: BarListPanel, hint: String): JPanel {
        val card = RoundedPanel(CARD, 12)
        card.layout = BorderLayout()
        card.border = EmptyBorder(10, 14, 10, 14)

        val head = JPanel(BorderLayout())
        head.isOpaque = false
        val t = JLabel("工具热力")
        t.font = UI_B
        t.foreground = TX
        val h = JLabel(hint)
        h.font = SMALL
        h.foreground = MUT
        head.add(t, BorderLayout.WEST)
        head.add(h, BorderLayout.EAST)

        card.add(head, BorderLayout.NORTH)
        card.add(bars, BorderLayout.CENTER)
        return card
    }

    private fun buildFeedCard(): JPanel {
        val card = RoundedPanel(CARD, 12)
        card.layout = BorderLayout()
        card.border = EmptyBorder(10, 14, 10, 14)

        val head = JPanel(BorderLayout())
        head.isOpaque = false
        val t = JLabel("最近活动")
        t.font = UI_B
        t.foreground = TX
        val h = JLabel("实时")
        h.font = SMALL
        h.foreground = MUT
        head.add(t, BorderLayout.WEST)
        head.add(h, BorderLayout.EAST)

        card.add(head, BorderLayout.NORTH)
        card.add(feedPanel, BorderLayout.CENTER)
        return card
    }

    // ── Endpoints page ───────────────────────────────────────────────────────
    private fun buildEndpointsPage(): JComponent {
        val page = ScrollablePanel(BG)
        page.layout = BoxLayout(page, BoxLayout.Y_AXIS)
        page.border = EmptyBorder(12, 16, 12, 16)

        page.add(fixHeight(sectionTitle("接入端点", "所有服务仅监听 127.0.0.1"), 36))
        page.add(Box.createVerticalStrut(6))
        page.add(fixHeight(endpointRow("MCP · SSE", "http://127.0.0.1:9876/", "推荐 · Claude Code / Cursor 原生 SSE", BLUE, "复制"), 74))
        page.add(Box.createVerticalStrut(8))
        page.add(fixHeight(endpointRow("MCP · Streamable HTTP", "http://127.0.0.1:9877/", "HTTP 传输 · 适合无 SSE 能力的客户端", CYAN, "复制"), 74))
        page.add(Box.createVerticalStrut(8))
        page.add(fixHeight(endpointRow("Mission Control · 看板", "http://127.0.0.1:9878/", "浏览器打开 · 发现 / 抓包 / 规则", VIOLET, "打开"), 74))
        page.add(Box.createVerticalStrut(12))
        page.add(fixHeight(buildConfigCard(), 190))
        return scrollable(page)
    }

    private fun sectionTitle(title: String, sub: String): JPanel {
        val p = JPanel(BorderLayout())
        p.isOpaque = false
        val t = JLabel(title)
        t.font = TITLE_FONT
        t.foreground = TX
        val s = JLabel(sub)
        s.font = SMALL
        s.foreground = MUT
        p.add(t, BorderLayout.WEST)
        p.add(s, BorderLayout.EAST)
        return p
    }

    private fun endpointRow(name: String, url: String, desc: String, accent: Color, action: String): JPanel {
        val card = RoundedPanel(CARD, 12)
        card.layout = BorderLayout()
        card.border = EmptyBorder(10, 14, 10, 12)

        val left = JPanel()
        left.layout = BoxLayout(left, BoxLayout.Y_AXIS)
        left.isOpaque = false

        val top = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0))
        top.isOpaque = false
        top.add(DotGadget(accent, 8))
        val tl = JLabel(name)
        tl.font = UI_B
        tl.foreground = accent
        top.add(tl)
        top.alignmentX = Component.LEFT_ALIGNMENT
        left.add(top)
        left.add(Box.createVerticalStrut(2))

        val ul = JLabel(url)
        ul.font = MONO
        ul.foreground = TX
        ul.alignmentX = Component.LEFT_ALIGNMENT
        left.add(ul)

        val dl = JLabel(desc)
        dl.font = SMALL
        dl.foreground = MUT
        dl.alignmentX = Component.LEFT_ALIGNMENT
        left.add(dl)
        card.add(left, BorderLayout.CENTER)

        val btn = brandButton(action)
        btn.addActionListener {
            if (action == "打开") browse(url) else copyToClipboard(url)
        }
        val box = JPanel(FlowLayout(FlowLayout.RIGHT, 0, 0))
        box.isOpaque = false
        box.add(btn)
        card.add(box, BorderLayout.EAST)
        return card
    }

    private fun buildConfigCard(): JPanel {
        val card = RoundedPanel(CARD, 12)
        card.layout = BorderLayout()
        card.border = EmptyBorder(10, 14, 10, 14)

        val head = JPanel(BorderLayout())
        head.isOpaque = false
        val t = JLabel("客户端配置 · SSE")
        t.font = UI_B
        t.foreground = TX
        head.add(t, BorderLayout.WEST)
        val act = JPanel(FlowLayout(FlowLayout.RIGHT, 0, 0))
        act.isOpaque = false
        act.add(copyConfigButton)
        head.add(act, BorderLayout.EAST)
        card.add(head, BorderLayout.NORTH)

        val area = JTextArea(mcpConfigJson)
        area.isEditable = false
        area.isOpaque = true
        area.background = Color(0xF8, 0xFA, 0xFC)
        area.foreground = TX2
        area.font = MONO
        area.border = EmptyBorder(6, 8, 6, 8)
        area.isFocusable = false

        val sp = JScrollPane(area)
        sp.border = BorderFactory.createLineBorder(BORDER, 1)
        sp.verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_NEVER
        sp.horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
        sp.minimumSize = Dimension(0, 0)
        card.add(sp, BorderLayout.CENTER)
        return card
    }

    // ── Tools page ───────────────────────────────────────────────────────────
    private fun buildToolsPage(): JComponent {
        val page = ScrollablePanel(BG)
        page.layout = BoxLayout(page, BoxLayout.Y_AXIS)
        page.border = EmptyBorder(12, 16, 12, 16)

        page.add(fixHeight(sectionTitle("工具热力", "本次会话中 AI 调用的 MCP 工具排行"), 36))
        page.add(Box.createVerticalStrut(6))
        page.add(fixHeight(buildToolsMetricsRow(), 74))
        page.add(Box.createVerticalStrut(10))
        page.add(fixHeight(buildHotToolsCard(hotBarsPage, "TOP 6"), 300))
        return scrollable(page)
    }

    private fun buildToolsMetricsRow(): JPanel {
        val row = JPanel(GridLayout(1, 4, 10, 0))
        row.isOpaque = false
        row.add(metricTile("可用工具", tAvail, CYAN))
        row.add(metricTile("已用工具", tUsed, BLUE))
        row.add(metricTile("总调用", tCalls, VIOLET))
        row.add(metricTile("活跃连接", tConn, GREEN))
        return row
    }

    // ── Logs page ────────────────────────────────────────────────────────────
    private fun buildLogsPage(): JComponent {
        val page = JPanel(BorderLayout())
        page.background = BG
        page.border = EmptyBorder(10, 16, 12, 16)
        page.add(buildLogToolbar(), BorderLayout.NORTH)
        page.add(buildLogTablePanel(), BorderLayout.CENTER)
        return page
    }

    private fun buildLogToolbar(): JPanel {
        val bar = JPanel()
        bar.layout = BoxLayout(bar, BoxLayout.Y_AXIS)
        bar.isOpaque = false
        bar.border = EmptyBorder(0, 0, 8, 0)

        val row1 = JPanel(BorderLayout())
        row1.isOpaque = false
        val title = JLabel("活动日志")
        title.font = TITLE_FONT
        title.foreground = TX
        row1.add(title, BorderLayout.WEST)

        val actions = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0))
        actions.isOpaque = false
        styleCheckBox(autoScrollCheckBox)
        actions.add(autoScrollCheckBox)
        actions.add(clearButton)
        actions.add(exportButton)
        row1.add(actions, BorderLayout.EAST)

        val row2 = JPanel(BorderLayout())
        row2.isOpaque = false
        val chips = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0))
        chips.isOpaque = false
        val cap = JLabel("筛选")
        cap.font = SMALL
        cap.foreground = MUT
        chips.add(cap)
        val group = ButtonGroup()
        val defs = listOf(
            "全部" to null,
            "INFO" to "INFO",
            "EVENT" to "EVENT",
            "WARN" to "WARN",
            "ERROR" to "ERROR",
            "DEBUG" to "DEBUG"
        )
        defs.forEach { (label, level) ->
            val chip = filterChip(label)
            group.add(chip)
            if (level == null) chip.isSelected = true
            chip.addActionListener {
                if (chip.isSelected) {
                    levelFilter = level
                    applyLogFilter()
                }
            }
            chips.add(chip)
        }
        row2.add(chips, BorderLayout.WEST)

        val searchBox = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0))
        searchBox.isOpaque = false
        val sc = JLabel("搜索")
        sc.font = SMALL
        sc.foreground = MUT
        styleSearchField(searchField)
        searchBox.add(sc)
        searchBox.add(searchField)
        row2.add(searchBox, BorderLayout.EAST)

        row1.alignmentX = Component.LEFT_ALIGNMENT
        row2.alignmentX = Component.LEFT_ALIGNMENT
        row1.maximumSize = Dimension(Int.MAX_VALUE, 30)
        row2.maximumSize = Dimension(Int.MAX_VALUE, 30)
        bar.add(row1)
        bar.add(Box.createVerticalStrut(6))
        bar.add(row2)
        return bar
    }

    private fun filterChip(text: String): JToggleButton {
        val b = object : JToggleButton(text) {
            override fun paintComponent(g: Graphics) {
                val g2 = g.create() as Graphics2D
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.color = if (isSelected) Color(0xE0, 0xF2, 0xFE) else CARD_HI
                g2.fillRoundRect(0, 0, width, height, 9, 9)
                g2.color = if (isSelected) CYAN else BORDER
                g2.drawRoundRect(0, 0, width - 1, height - 1, 9, 9)
                g2.dispose()
                foreground = if (isSelected) CYAN else TX2
                super.paintComponent(g)
            }
        }
        b.isContentAreaFilled = false
        b.isBorderPainted = false
        b.isFocusPainted = false
        b.isOpaque = false
        b.font = SMALL
        b.foreground = TX2
        b.border = EmptyBorder(3, 10, 3, 10)
        b.cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        return b
    }

    private fun buildLogTablePanel(): JPanel {
        val wrapper = JPanel(BorderLayout())
        wrapper.background = BG
        wrapper.minimumSize = Dimension(0, 0)

        logTable.background = Color(0xFF, 0xFF, 0xFF)
        logTable.foreground = Color(0x33, 0x41, 0x55)
        logTable.font = MONO
        logTable.rowHeight = 22
        logTable.setShowGrid(false)
        logTable.intercellSpacing = Dimension(0, 0)
        logTable.fillsViewportHeight = true
        logTable.autoResizeMode = JTable.AUTO_RESIZE_LAST_COLUMN
        logTable.selectionModel.selectionMode = ListSelectionModel.MULTIPLE_INTERVAL_SELECTION
        logTable.selectionBackground = Color(0xE2, 0xE8, 0xF0)
        logTable.selectionForeground = TX
        logTable.rowSorter = logSorter

        val header = logTable.tableHeader
        header.background = BG2
        header.foreground = TX2
        header.font = UI_B
        header.reorderingAllowed = false
        header.border = BorderFactory.createMatteBorder(0, 0, 1, 0, BORDER)
        header.preferredSize = Dimension(header.preferredSize.width, 28)
        header.defaultRenderer = object : DefaultTableCellRenderer() {
            override fun getTableCellRendererComponent(
                table: JTable,
                value: Any?,
                isSelected: Boolean,
                hasFocus: Boolean,
                row: Int,
                column: Int
            ): Component {
                val c = super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column)
                background = Color(0xF8, 0xFA, 0xFC)
                foreground = TX2
                font = UI_B
                border = EmptyBorder(0, 8, 0, 8)
                return c
            }
        }

        logTable.columnModel.getColumn(0).apply { preferredWidth = 190; maxWidth = 220; minWidth = 178 }
        logTable.columnModel.getColumn(1).apply { preferredWidth = 64; maxWidth = 90; minWidth = 56 }
        logTable.columnModel.getColumn(2).apply { preferredWidth = 110; maxWidth = 160; minWidth = 88 }
        logTable.columnModel.getColumn(3).preferredWidth = 640
        logTable.columnModel.getColumn(1).cellRenderer = LevelCellRenderer()

        logScrollPane.viewport.background = Color(0xFF, 0xFF, 0xFF)
        logScrollPane.setColumnHeaderView(logTable.tableHeader)
        logScrollPane.border = BorderFactory.createLineBorder(BORDER, 1)
        logScrollPane.verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_ALWAYS
        logScrollPane.minimumSize = Dimension(0, 0)

        wrapper.add(logScrollPane, BorderLayout.CENTER)
        return wrapper
    }

    // ── About page ───────────────────────────────────────────────────────────
    private fun buildAboutPage(): JComponent {
        val page = ScrollablePanel(BG)
        page.layout = BoxLayout(page, BoxLayout.Y_AXIS)
        page.border = EmptyBorder(12, 16, 12, 16)

        val hero = RoundedPanel(CARD, 14)
        hero.layout = BorderLayout()
        hero.border = EmptyBorder(18, 20, 18, 20)
        val row = JPanel(FlowLayout(FlowLayout.LEFT, 14, 0))
        row.isOpaque = false
        row.add(aboutLogo)
        val stack = JPanel()
        stack.layout = BoxLayout(stack, BoxLayout.Y_AXIS)
        stack.isOpaque = false
        val nm = JLabel(BuildInfo.NAME)
        nm.font = Font(Font.DIALOG, Font.BOLD, 20)
        nm.foreground = TX
        val ver = JLabel("v" + BuildInfo.VERSION + "  ·  by " + BuildInfo.AUTHOR)
        ver.font = UI
        ver.foreground = TX2
        stack.add(nm)
        stack.add(ver)
        row.add(stack)
        hero.add(row, BorderLayout.WEST)
        page.add(fixHeight(hero, 100))

        page.add(Box.createVerticalStrut(10))
        val body = RoundedPanel(CARD, 12)
        body.layout = BorderLayout()
        body.border = EmptyBorder(14, 16, 14, 16)
        val text = JTextArea(aboutText())
        text.isEditable = false
        text.isOpaque = false
        text.lineWrap = true
        text.wrapStyleWord = true
        text.foreground = TX2
        text.font = UI
        text.border = BorderFactory.createEmptyBorder()
        body.add(text, BorderLayout.CENTER)
        page.add(fixHeight(body, 260))

        page.add(Box.createVerticalStrut(10))
        val links = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0))
        links.isOpaque = false
        val gh = brandButton("GitHub 仓库")
        gh.addActionListener { browse("https://github.com/moyan222/conductor-mcp") }
        val dash = brandButton("打开看板")
        dash.addActionListener { browse("http://127.0.0.1:9878/") }
        links.add(gh)
        links.add(dash)
        page.add(fixHeight(links, 40))
        return scrollable(page)
    }

    private fun aboutText(): String = """
ConductorMCP 把 Burp Suite 的能力完整封装为 MCP 工具（137 个工具 / 14 个资源），让 Claude Code、Cursor 等 AI 客户端直接读取代理历史、重放请求、发起扫描、做带外验证。

· 所有服务只监听 127.0.0.1，数据不出本机
· AI 的每个请求都经过 Burp，历史可回溯、可复现
· 发现看板与日志随 Burp 项目持久化
· 兼容 Burp Suite Professional 2025.1+，缺失 API 自动优雅降级

GitHub：github.com/moyan222/conductor-mcp
""".trimIndent()

    // ── Layout helpers ───────────────────────────────────────────────────────
    private fun fixHeight(c: JComponent, h: Int): JComponent {
        c.alignmentX = Component.LEFT_ALIGNMENT
        c.preferredSize = Dimension(c.preferredSize.width, h)
        c.minimumSize = Dimension(0, h)
        c.maximumSize = Dimension(Int.MAX_VALUE, h)
        return c
    }

    private fun scrollable(view: JComponent): JScrollPane {
        val sp = JScrollPane(view)
        sp.border = BorderFactory.createEmptyBorder()
        sp.background = BG
        sp.viewport.background = BG
        sp.verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED
        sp.horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
        sp.verticalScrollBar.unitIncrement = 16
        sp.minimumSize = Dimension(0, 0)
        return sp
    }

    // ── Styling helpers ─────────────────────────────────────────────────────
    private fun stylePortField(field: JTextField) {
        field.background = Color(0xFF, 0xFF, 0xFF)
        field.foreground = TX
        field.caretColor = CYAN
        field.font = MONO
        field.border = BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(BORDER, 1),
            EmptyBorder(3, 6, 3, 6)
        )
        field.horizontalAlignment = JTextField.CENTER
        field.columns = 8
        field.preferredSize = Dimension(160, 30)
        field.minimumSize = Dimension(160, 30)
    }

    private fun styleSearchField(field: JTextField) {
        field.background = Color(0xFF, 0xFF, 0xFF)
        field.foreground = TX
        field.caretColor = CYAN
        field.font = UI
        field.border = BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(BORDER, 1),
            EmptyBorder(3, 8, 3, 8)
        )
        field.preferredSize = Dimension(170, 26)
    }

    private fun styleCheckBox(box: JCheckBox) {
        box.isOpaque = false
        box.foreground = TX2
        box.font = UI
        box.icon = CheckIcon(false)
        box.selectedIcon = CheckIcon(true)
    }

    private fun brandButton(
        text: String,
        primary: Boolean = false,
        latchColor: Color = BLUE,
        latchTextColor: Color = Color.WHITE
    ): BrandButton = BrandButton(text, primary, latchColor, latchTextColor)

    private fun chipLabel(text: String, fg: Color, bgc: Color): JLabel {
        val l = JLabel(" " + text + " ")
        l.font = SMALL_B
        l.foreground = fg
        l.background = bgc
        l.isOpaque = true
        l.border = EmptyBorder(2, 6, 2, 6)
        return l
    }

    private fun metricValue(text: String): JLabel {
        val l = JLabel(text)
        l.font = BIG_FONT
        return l
    }

    private fun copyToClipboard(text: String) {
        try {
            Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(text), null)
            log("INFO", "System", "已复制到剪贴板: " + text)
        } catch (e: Exception) {
            log("ERROR", "System", "复制失败: " + e.message)
        }
    }

    private fun browse(url: String) {
        try {
            Desktop.getDesktop().browse(URI(url))
        } catch (e: Exception) {
            log("WARN", "System", "无法打开浏览器，请手动访问 " + url)
        }
    }

    // ── Actions ─────────────────────────────────────────────────────────────
    private fun wireActions() {
        startButton.addActionListener { handleStartServer() }
        stopButton.addActionListener { handleStopServer() }
        restartButton.addActionListener { handleRestartServer() }
        clearButton.addActionListener { handleClearLog() }
        exportButton.addActionListener { handleExportLog() }
        exportQuickButton.addActionListener { handleExportLog() }
        restartQuickButton.addActionListener { handleRestartServer() }
        openDashboardButton.addActionListener { browse("http://127.0.0.1:9878/") }
        copyConfigQuick.addActionListener { copyToClipboard(mcpConfigJson) }
        copyConfigButton.addActionListener { copyToClipboard(mcpConfigJson) }
    }

    private fun wireLogSearch() {
        searchField.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent) {
                searchText = searchField.text
                applyLogFilter()
            }

            override fun removeUpdate(e: DocumentEvent) {
                searchText = searchField.text
                applyLogFilter()
            }

            override fun changedUpdate(e: DocumentEvent) {
                searchText = searchField.text
                applyLogFilter()
            }
        })
    }

    private fun applyLogFilter() {
        val lf = levelFilter
        val st = searchText.trim()
        if (lf == null && st.isEmpty()) {
            logSorter.rowFilter = null
            return
        }
        logSorter.rowFilter = object : RowFilter<DefaultTableModel, Int>() {
            override fun include(entry: RowFilter.Entry<out DefaultTableModel, out Int>): Boolean {
                if (lf != null && entry.getStringValue(1) != lf) return false
                if (st.isNotEmpty()) {
                    val sb = StringBuilder()
                    for (i in 0..3) {
                        sb.append(entry.getStringValue(i) ?: "").append(' ')
                    }
                    if (!sb.toString().contains(st, ignoreCase = true)) return false
                }
                return true
            }
        }
    }

    private fun handleStartServer() {
        val ssePort = parsePort(ssePortField.text, "SSE 端口")
        val httpPort = parsePort(httpPortField.text, "HTTP 端口")
        if (ssePort == null || httpPort == null) return
        if (ssePort == httpPort) {
            JOptionPane.showMessageDialog(
                mainPanel,
                "SSE 端口与 HTTP 端口不能相同。",
                "配置无效",
                JOptionPane.WARNING_MESSAGE
            )
            return
        }
        try {
            serverManager.start()
            serverRunning = true
            serverStartTime = System.currentTimeMillis()
            updateStatusIndicator(true)
            startButton.isEnabled = false
            stopButton.isEnabled = true
            restartButton.isEnabled = true
            ssePortField.isEditable = false
            httpPortField.isEditable = false
            log("INFO", "System", "MCP 服务已启动（SSE: $ssePort, HTTP: $httpPort）")
        } catch (e: Exception) {
            logError("System", "启动失败: " + e.message)
            JOptionPane.showMessageDialog(
                mainPanel,
                "启动失败: " + e.message,
                "服务器错误",
                JOptionPane.ERROR_MESSAGE
            )
        }
    }

    private fun handleStopServer() {
        try {
            serverManager.stop()
            serverRunning = false
            updateStatusIndicator(false)
            startButton.isEnabled = true
            stopButton.isEnabled = false
            restartButton.isEnabled = false
            ssePortField.isEditable = true
            httpPortField.isEditable = true
            log("INFO", "System", "MCP 服务已停止")
        } catch (e: Exception) {
            logError("System", "停止失败: " + e.message)
        }
    }

    private fun handleRestartServer() {
        log("INFO", "System", "正在重启 MCP 服务…")
        handleStopServer()
        Timer(500) {
            SwingUtilities.invokeLater { handleStartServer() }
        }.apply {
            isRepeats = false
            start()
        }
    }

    private fun handleClearLog() {
        SwingUtilities.invokeLater {
            logTableModel.rowCount = 0
            log("INFO", "System", "日志已清空")
        }
    }

    private fun handleExportLog() {
        val chooser = JFileChooser()
        chooser.dialogTitle = "导出活动日志"
        chooser.fileFilter = FileNameExtensionFilter("CSV 文件 (*.csv)", "csv")
        chooser.selectedFile = File(
            "conductor-log-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".csv"
        )

        if (chooser.showSaveDialog(mainPanel) != JFileChooser.APPROVE_OPTION) return

        var file = chooser.selectedFile
        if (!file.name.endsWith(".csv")) {
            file = File(file.absolutePath + ".csv")
        }

        try {
            file.bufferedWriter().use { writer ->
                writer.write("Timestamp,Level,Category,Message")
                writer.newLine()
                for (row in 0 until logTableModel.rowCount) {
                    val timestamp = escapeCSV(logTableModel.getValueAt(row, 0)?.toString() ?: "")
                    val level = escapeCSV(logTableModel.getValueAt(row, 1)?.toString() ?: "")
                    val category = escapeCSV(logTableModel.getValueAt(row, 2)?.toString() ?: "")
                    val message = escapeCSV(logTableModel.getValueAt(row, 3)?.toString() ?: "")
                    writer.write("$timestamp,$level,$category,$message")
                    writer.newLine()
                }
            }
            log("INFO", "System", "日志已导出: " + file.absolutePath + "（" + logTableModel.rowCount + " 行）")
        } catch (e: Exception) {
            logError("System", "导出失败: " + e.message)
        }
    }

    // ── Mini-app runtime page ────────────────────────────────────────────────
    private fun buildMiniAppPage(): JComponent {
        val page = JPanel(BorderLayout())
        page.background = BG
        page.border = EmptyBorder(10, 16, 12, 16)

        val bar = JPanel()
        bar.layout = BoxLayout(bar, BoxLayout.Y_AXIS)
        bar.isOpaque = false

        val row1 = JPanel(BorderLayout())
        row1.isOpaque = false
        val title = JLabel("小程序运行时")
        title.font = TITLE_FONT
        title.foreground = TX
        row1.add(title, BorderLayout.WEST)

        val actions = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0))
        actions.isOpaque = false
        val startBridge = brandButton("启动桥", primary = true)
        val stopBridge = brandButton("停止桥")
        actions.add(startBridge)
        actions.add(stopBridge)
        row1.add(actions, BorderLayout.EAST)

        val row2 = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0))
        row2.isOpaque = false
        val latchColor = Color(0xBF, 0xDB, 0xFE)
        val latchText = Color(0x1E, 0x40, 0xAF)
        val refreshBtn = brandButton("刷新状态", latchColor = latchColor, latchTextColor = latchText)
        val pagesBtn = brandButton("页面路由", latchColor = latchColor, latchTextColor = latchText)
        val netBtn = brandButton("抓当前页接口", latchColor = latchColor, latchTextColor = latchText)
        val clearBufBtn = brandButton("清空缓冲", latchColor = latchColor, latchTextColor = latchText)
        val clearBtn = brandButton("清空")
        miniAppActionButtons.clear()
        miniAppActionButtons.addAll(listOf(refreshBtn, pagesBtn, netBtn, clearBufBtn))
        val hint = JLabel("First 需先启动调试 · 桥: " + MiniAppBridge.baseUrl)
        hint.font = SMALL
        hint.foreground = MUT
        row2.add(refreshBtn)
        row2.add(pagesBtn)
        row2.add(netBtn)
        row2.add(clearBufBtn)
        row2.add(clearBtn)
        row2.add(hint)

        bar.add(row1)
        bar.add(Box.createVerticalStrut(6))
        bar.add(row2)
        page.add(bar, BorderLayout.NORTH)

        miniAppOutput.isEditable = false
        miniAppOutput.isOpaque = true
        miniAppOutput.background = Color(0xF8, 0xFA, 0xFC)
        miniAppOutput.foreground = TX2
        miniAppOutput.font = MONO
        miniAppOutput.border = EmptyBorder(8, 10, 8, 10)
        miniAppOutput.lineWrap = true
        miniAppOutput.text = "先确认 First 已「启动调试」，再点「刷新状态」。\n" +
            "桥地址: " + MiniAppBridge.baseUrl + "\n" +
            "若桥未运行，可点「启动桥」由插件拉起。"

        val sp = JScrollPane(miniAppOutput)
        sp.border = BorderFactory.createLineBorder(BORDER, 1)
        sp.verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED
        sp.horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
        page.add(sp, BorderLayout.CENTER)

        refreshBtn.addActionListener { runMiniAppCall("miniapp_status", "状态", refreshBtn) }
        pagesBtn.addActionListener { runMiniAppCall("miniapp_pages", "页面路由", pagesBtn) }
        netBtn.addActionListener { loadMiniAppNetwork(netBtn) }
        clearBufBtn.addActionListener { clearMiniAppNetwork(clearBufBtn) }
        clearBtn.addActionListener { miniAppOutput.text = "" }
        startBridge.addActionListener { startMiniAppBridge() }
        stopBridge.addActionListener { stopMiniAppBridge() }
        return page
    }

    private fun setMiniAppLatched(button: BrandButton?) {
        miniAppActionButtons.forEach { it.latched = false }
        button?.latched = true
    }

    private fun runMiniAppCall(
        tool: String,
        label: String,
        button: BrandButton? = null,
        args: JsonObject = JsonObject(emptyMap())
    ) {
        miniAppOutput.text = "正在请求 $label …"
        button?.let {
            setMiniAppLatched(it)
            it.isEnabled = false
        }
        object : SwingWorker<String, Void>() {
            override fun doInBackground(): String = try {
                MiniAppFormat.pretty(MiniAppBridge.call(tool, args))
            } catch (e: Exception) {
                "ERROR: " + (e.message ?: e.javaClass.simpleName)
            }

            override fun done() {
                miniAppOutput.text = try {
                    get()
                } catch (e: Exception) {
                    "ERROR: " + e.message
                }
                miniAppOutput.caretPosition = 0
                button?.let {
                    it.isEnabled = true
                }
            }
        }.execute()
    }

    private fun loadMiniAppNetwork(button: BrandButton) {
        miniAppOutput.text = "正在抓取当前页接口 …"
        setMiniAppLatched(button)
        button.isEnabled = false
        object : SwingWorker<List<JsonElement>, Void>() {
            override fun doInBackground(): List<JsonElement> {
                val raw = MiniAppBridge.call("miniapp_network_drain")
                val element = Json.parseToJsonElement(raw)
                return if (element is JsonArray) element.toList() else emptyList()
            }

            override fun done() {
                try {
                    val fresh = get()
                    if (fresh.isNotEmpty()) {
                        miniAppNetEntries.addAll(fresh)
                    }
                    miniAppOutput.text = if (miniAppNetEntries.isEmpty()) {
                        "暂无接口记录。先在小程序里点几个页面，再点「抓当前页接口」。"
                    } else {
                        MiniAppFormat.pretty(JsonArray(miniAppNetEntries).toString())
                    }
                    miniAppOutput.caretPosition = 0
                } catch (e: Exception) {
                    miniAppOutput.text = "ERROR: " + (e.message ?: e.javaClass.simpleName)
                } finally {
                    button.isEnabled = true
                }
            }
        }.execute()
    }

    private fun clearMiniAppNetwork(button: BrandButton? = null) {
        miniAppNetEntries.clear()
        setMiniAppLatched(button)
        miniAppOutput.text = "本地缓冲已清空，正在清理桥缓冲 …"
        object : SwingWorker<String, Void>() {
            override fun doInBackground(): String = try {
                MiniAppBridge.call("miniapp_network_drain")
                "缓冲已清空。"
            } catch (e: Exception) {
                "本地已清空（桥缓冲清理失败: " + (e.message ?: "unknown") + "）"
            }

            override fun done() {
                miniAppOutput.text = try {
                    get()
                } catch (e: Exception) {
                    "ERROR: " + e.message
                }
            }
        }.execute()
    }

    private fun startMiniAppBridge() {
        if (MiniAppBridge.reachable()) {
            miniAppOutput.text = "桥已在运行: " + MiniAppBridge.baseUrl + "\n正在刷新状态…"
            runMiniAppCall("miniapp_status", "状态")
            return
        }
        try {
            val pb = ProcessBuilder(
                "python",
                "D:/burpchajian/miniapp-runtime-mcp/server.py",
                "--http-port", "6399"
            )
            pb.redirectErrorStream(true)
            bridgeProcess = pb.start()
            miniAppOutput.text = "正在启动桥…（需 First 已启动调试）"
            Timer(1500) { runMiniAppCall("miniapp_status", "状态") }.apply {
                isRepeats = false
                start()
            }
        } catch (e: Exception) {
            miniAppOutput.text = "启动失败: " + e.message
        }
    }

    private fun stopMiniAppBridge() {
        bridgeProcess?.destroy()
        bridgeProcess = null
        miniAppOutput.text = "桥已停止（若为外部启动，请手动结束对应进程）"
    }

    // ── Event bus ───────────────────────────────────────────────────────────
    private fun wireEventBusSubscription() {
        eventSubscriptionId = eventBus.subscribe(emptyList()) { event ->
            totalEvents.incrementAndGet()
            log("EVENT", event.type, buildEventSummary(event.type, event.data.toString()))
        }
    }

    private fun buildEventSummary(type: String, dataJson: String): String {
        val maxLen = 200
        return if (dataJson.length > maxLen) dataJson.substring(0, maxLen) + "..." else dataJson
    }

    // ── Periodic refresh ────────────────────────────────────────────────────
    private fun refreshPeriodicState() {
        SwingUtilities.invokeLater {
            if (serverRunning) {
                val elapsed = System.currentTimeMillis() - serverStartTime
                uptimeLabel.text = formatDuration(elapsed)
            }
            mCalls.text = NUMBER_FORMAT.format(totalToolCalls.get())
            mEvents.text = NUMBER_FORMAT.format(totalEvents.get())
            mErrors.text = NUMBER_FORMAT.format(totalErrors.get())
            tUsed.text = perToolCounts.size.toString()
            tCalls.text = NUMBER_FORMAT.format(totalToolCalls.get())

            val wsConnections = stateManager.websocketConnections.values.count { it.status == "connected" }
            mConn.text = wsConnections.toString()
            tConn.text = wsConnections.toString()

            heroSub.text = "SSE :" + ssePortField.text.trim() + "   ·   HTTP :" + httpPortField.text.trim() + "   ·   Dashboard :9878"
            navStatLabel.text = "调用 " + NUMBER_FORMAT.format(totalToolCalls.get()) + " · 错误 " + NUMBER_FORMAT.format(totalErrors.get())

            updateFeed()
            updateHotTools()
        }
    }

    private fun updateFeed() {
        val total = logTableModel.rowCount
        val start = (total - 8).coerceAtLeast(0)
        val rows = ArrayList<FeedRow>()
        for (i in start until total) {
            val ts = logTableModel.getValueAt(i, 0)?.toString() ?: ""
            val time = if (ts.length >= 19) ts.substring(11, 19) else ts
            val level = logTableModel.getValueAt(i, 1)?.toString() ?: "INFO"
            val message = logTableModel.getValueAt(i, 3)?.toString() ?: ""
            rows.add(FeedRow(time, level, message))
        }
        val signature = rows.joinToString("|") { it.time + it.level + it.message }
        if (signature != lastFeedSignature) {
            lastFeedSignature = signature
            feedPanel.setRows(rows)
        }
    }

    private fun updateHotTools() {
        val top = perToolCounts.entries
            .sortedByDescending { it.value.get() }
            .take(6)
        val max = top.firstOrNull()?.value?.get() ?: 0L
        val data = top.map { Triple(it.key, it.value.get(), max) }
        val signature = data.joinToString("|") { it.first + ":" + it.second }
        if (signature != lastHotSignature) {
            lastHotSignature = signature
            hotBars.setData(data)
            hotBarsPage.setData(data)
        }
    }

    private fun updateStatusIndicator(running: Boolean) {
        val color = if (running) GREEN else RED
        headerDot.setDotColor(color)
        heroDot.setDotColor(color)
        statusText.text = if (running) "运行中" else "已停止"
        statusText.foreground = color
        heroTitle.text = if (running) "MCP 服务运行中" else "MCP 服务已停止"
        startButton.latched = running
        stopButton.latched = !running
    }

    // ── Utilities ───────────────────────────────────────────────────────────
    private fun parsePort(text: String, fieldName: String): Int? {
        val port = text.trim().toIntOrNull()
        if (port == null || port < 1 || port > 65535) {
            JOptionPane.showMessageDialog(
                mainPanel,
                fieldName + " 必须是 1-65535 之间的数字。",
                "端口无效",
                JOptionPane.WARNING_MESSAGE
            )
            return null
        }
        return port
    }

    private fun formatDuration(millis: Long): String {
        val totalSeconds = millis / 1000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return String.format("%02d:%02d:%02d", hours, minutes, seconds)
    }

    private fun escapeCSV(value: String): String {
        return if (value.contains(",") || value.contains("\"") || value.contains("\n")) {
            "\"" + value.replace("\"", "\"\"") + "\""
        } else {
            value
        }
    }
}

// ── Custom widgets (file-private) ───────────────────────────────────────────

private class BrandButton(
    text: String,
    private val primary: Boolean,
    private val latchColor: Color,
    private val latchTextColor: Color = Color.WHITE
) : JButton(text) {
    var latched: Boolean = false
        set(value) {
            field = value
            repaint()
        }

    init {
        isContentAreaFilled = false
        isBorderPainted = false
        isFocusPainted = false
        isOpaque = false
        foreground = TX
        font = UI
        border = EmptyBorder(4, 12, 4, 12)
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    }

    private fun darken(c: Color): Color = Color(
        (c.red * 0.82).toInt().coerceIn(0, 255),
        (c.green * 0.82).toInt().coerceIn(0, 255),
        (c.blue * 0.82).toInt().coerceIn(0, 255)
    )

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)

        val pressedNow = model.isPressed && isEnabled
        val base = if (primary) BLUE else CARD_HI
        val hoverFill = if (primary) darken(BLUE) else Color(0xE2, 0xE8, 0xF0)
        val fill = when {
            latched -> if (pressedNow) darken(latchColor) else latchColor
            pressedNow -> darken(base)
            model.isRollover -> hoverFill
            else -> base
        }
        g2.color = fill
        g2.fillRoundRect(0, 0, width, height, 8, 8)

        g2.color = when {
            latched -> darken(latchColor)
            primary -> darken(BLUE)
            else -> BORDER
        }
        g2.drawRoundRect(0, 0, width - 1, height - 1, 8, 8)

        if (latched || pressedNow) {
            g2.color = Color(0, 0, 0, 55)
            g2.drawLine(2, 1, width - 3, 1)
            g2.drawLine(1, 2, 1, height - 3)
            g2.color = Color(255, 255, 255, 95)
            g2.drawLine(2, height - 2, width - 3, height - 2)
        }

        g2.dispose()
        foreground = when {
            latched -> latchTextColor
            !isEnabled -> MUT
            primary -> Color.WHITE
            else -> TX
        }
        super.paintComponent(g)
    }
}

private class PulseDot(private var color: Color, private val d: Int = 10) : JComponent() {
    private var phase = 0.0
    private val timer = Timer(60) {
        phase += 0.06
        if (phase > 1.0) phase -= 1.0
        repaint()
    }

    init {
        isOpaque = false
        preferredSize = Dimension(d + 10, d + 10)
        timer.start()
    }

    fun setDotColor(c: Color) {
        color = c
        repaint()
    }

    fun dispose() {
        timer.stop()
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        val cx = width / 2
        val cy = height / 2
        val ringR = (d / 2 + phase * 6).toInt()
        g2.color = Color(color.red, color.green, color.blue, (120 * (1 - phase)).toInt())
        g2.stroke = BasicStroke(1.5f)
        g2.drawOval(cx - ringR, cy - ringR, ringR * 2, ringR * 2)
        g2.color = color
        g2.fillOval(cx - d / 2, cy - d / 2, d, d)
        g2.dispose()
    }
}

private class DotGadget(private val color: Color, private val d: Int = 8) : JComponent() {
    init {
        isOpaque = false
        preferredSize = Dimension(d, d)
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g2.color = color
        g2.fillOval(0, 0, d, d)
        g2.dispose()
    }
}

private class LogoMark(private val size: Int = 26) : JComponent() {
    private var angle = 0.0
    private val timer = Timer(40) {
        angle += 4.5
        if (angle >= 360.0) angle -= 360.0
        repaint()
    }

    init {
        isOpaque = false
        preferredSize = Dimension(size, size)
        timer.start()
    }

    fun dispose() {
        timer.stop()
    }

    private fun angDist(a: Double, b: Double): Double {
        val d = Math.abs(a - b) % 360.0
        return if (d > 180.0) 360.0 - d else d
    }

    private fun ring(g2: Graphics2D, cx: Double, cy: Double, r: Double) {
        g2.drawOval((cx - r).toInt(), (cy - r).toInt(), (r * 2).toInt(), (r * 2).toInt())
    }

    private fun node(g2: Graphics2D, cx: Double, cy: Double, r: Double, rad: Double, color: Color) {
        val x = cx + Math.cos(rad) * r
        val y = cy - Math.sin(rad) * r
        g2.color = Color(color.red, color.green, color.blue, 80)
        g2.fillOval((x - 2.6).toInt(), (y - 2.6).toInt(), 6, 6)
        g2.color = color
        g2.fillOval((x - 1.2).toInt(), (y - 1.2).toInt(), 3, 3)
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        val cx = size / 2.0
        val cy = size / 2.0
        val r = size / 2.0 - 2.0

        g2.stroke = BasicStroke(1f)
        g2.color = Color(CYAN.red, CYAN.green, CYAN.blue, 55)
        ring(g2, cx, cy, r)
        g2.color = Color(VIOLET.red, VIOLET.green, VIOLET.blue, 45)
        ring(g2, cx, cy, r * 0.62)

        val ticks = if (size >= 32) 24 else 16
        for (i in 0 until ticks) {
            val deg = i * 360.0 / ticks
            val dist = angDist(deg, angle)
            val alpha = (30 + 195.0 * (1.0 - dist / 180.0)).toInt().coerceIn(30, 225)
            val col = if (i % 3 == 0) VIOLET else CYAN
            g2.color = Color(col.red, col.green, col.blue, alpha)
            val rad = Math.toRadians(deg)
            val len = if (i % 3 == 0) 4.2 else 2.8
            val x1 = cx + Math.cos(rad) * (r - 1.0)
            val y1 = cy - Math.sin(rad) * (r - 1.0)
            val x2 = cx + Math.cos(rad) * (r - 1.0 - len)
            val y2 = cy - Math.sin(rad) * (r - 1.0 - len)
            g2.drawLine(x1.toInt(), y1.toInt(), x2.toInt(), y2.toInt())
        }

        for (k in 0 until 6) {
            val start = angle - k * 12.0
            val alpha = (150 - k * 22).coerceAtLeast(25)
            g2.color = Color(CYAN.red, CYAN.green, CYAN.blue, alpha)
            g2.stroke = BasicStroke((2.1f - k * 0.22f).coerceAtLeast(0.8f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g2.drawArc((cx - r).toInt(), (cy - r).toInt(), (r * 2).toInt(), (r * 2).toInt(), start.toInt(), 14)
        }

        val lead = Math.toRadians(angle)
        g2.color = Color(CYAN.red, CYAN.green, CYAN.blue, 210)
        g2.stroke = BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g2.drawLine(cx.toInt(), cy.toInt(), (cx + Math.cos(lead) * r).toInt(), (cy - Math.sin(lead) * r).toInt())

        node(g2, cx, cy, r * 0.82, Math.toRadians(angle * 1.55), VIOLET)
        node(g2, cx, cy, r * 0.58, Math.toRadians(360.0 - angle * 1.15), CYAN)

        val pulse = 0.75 + 0.25 * Math.sin(Math.toRadians(angle * 3.0))
        val core = (size * 0.075 * pulse + 1.4).coerceAtLeast(1.4)
        for (k in 3 downTo 1) {
            g2.color = Color(CYAN.red, CYAN.green, CYAN.blue, 18 * k)
            g2.fillOval((cx - core * k).toInt(), (cy - core * k).toInt(), (core * k * 2).toInt(), (core * k * 2).toInt())
        }
        g2.color = CYAN
        g2.fillOval((cx - core).toInt(), (cy - core).toInt(), (core * 2).toInt(), (core * 2).toInt())
        g2.color = Color(0xFF, 0xFF, 0xFF, 220)
        g2.fillOval((cx - 1).toInt(), (cy - 1).toInt(), 2, 2)

        g2.dispose()
    }
}

private class RoundedPanel(
    private val fill: Color,
    private val radius: Int,
    private val stroke: Color = BORDER
) : JPanel() {
    init {
        isOpaque = false
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g2.color = fill
        g2.fillRoundRect(0, 0, width - 1, height - 1, radius, radius)
        g2.color = stroke
        g2.drawRoundRect(0, 0, width - 1, height - 1, radius, radius)
        g2.dispose()
        super.paintComponent(g)
    }
}

private class ScrollablePanel(bg: Color) : JPanel(), Scrollable {
    init {
        background = bg
        isOpaque = true
    }

    override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
    override fun getScrollableUnitIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int = 16
    override fun getScrollableBlockIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int =
        visibleRect.height.coerceAtLeast(16)

    override fun getScrollableTracksViewportWidth(): Boolean = true
    override fun getScrollableTracksViewportHeight(): Boolean = false
}

private class FeedPanel(private val bg: Color) : JPanel() {
    private var rows: List<FeedRow> = emptyList()

    init {
        isOpaque = false
    }

    fun setRows(r: List<FeedRow>) {
        rows = r
        repaint()
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        var y = 10
        if (rows.isEmpty()) {
            g2.font = SMALL
            g2.color = MUT
            g2.drawString("等待事件…", 8, y + 10)
            g2.dispose()
            return
        }
        rows.forEach { r ->
            g2.color = levelColor(r.level)
            g2.fillOval(6, y + 3, 6, 6)
            g2.font = MONO_S
            g2.color = MUT
            g2.drawString(r.time, 18, y + 9)
            g2.font = UI
            g2.color = if (r.level == "ERROR") RED else TX2
            val textX = 78
            val maxW = width - textX - 8
            g2.drawString(ellipsize(g2, r.message, maxW), textX, y + 9)
            y += 26
        }
        g2.dispose()
    }

    private fun ellipsize(g2: Graphics2D, s: String, maxW: Int): String {
        if (maxW <= 0) return ""
        if (g2.fontMetrics.stringWidth(s) <= maxW) return s
        var end = s.length
        while (end > 0 && g2.fontMetrics.stringWidth(s.substring(0, end) + "…") > maxW) end--
        return s.substring(0, end) + "…"
    }
}

private class BarListPanel : JPanel() {
    private var data: List<Triple<String, Long, Long>> = emptyList()

    init {
        isOpaque = false
    }

    fun setData(d: List<Triple<String, Long, Long>>) {
        data = d
        repaint()
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        if (data.isEmpty()) {
            g2.font = SMALL
            g2.color = MUT
            g2.drawString("暂无工具调用记录", 8, 24)
            g2.dispose()
            return
        }
        var y = 12
        val labelW = 150
        val countW = 48
        data.forEach { (name, count, max) ->
            g2.font = UI
            g2.color = TX2
            val nm = if (name.length > 22) name.substring(0, 21) + "…" else name
            g2.drawString(nm, 2, y + 10)

            val x0 = labelW
            val barW = (width - labelW - countW - 8).coerceAtLeast(10)
            val frac = if (max <= 0L) 0.0 else count.toDouble() / max
            g2.color = Color(0xED, 0xF1, 0xF6)
            g2.fillRoundRect(x0, y + 2, barW, 10, 6, 6)
            g2.color = if (frac > 0.66) CYAN else if (frac > 0.33) BLUE else VIOLET
            g2.fillRoundRect(x0, y + 2, (barW * frac).toInt().coerceAtLeast(4), 10, 6, 6)

            g2.font = MONO_S
            g2.color = TX
            val cs = NUMBER_FORMAT.format(count)
            g2.drawString(cs, width - countW - 4 + (countW - g2.fontMetrics.stringWidth(cs)) / 2, y + 11)
            y += 26
        }
        g2.dispose()
    }
}

private class NavItem(
    private val icon: Int,
    val key: String,
    private val label: String,
    private val onClick: () -> Unit
) : JComponent() {
    var selected: Boolean = false
        set(value) {
            field = value
            repaint()
        }
    private var hover = false

    init {
        isOpaque = false
        alignmentX = Component.LEFT_ALIGNMENT
        preferredSize = Dimension(150, 38)
        minimumSize = Dimension(0, 38)
        maximumSize = Dimension(Int.MAX_VALUE, 38)
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addMouseListener(object : MouseAdapter() {
            override fun mouseEntered(e: MouseEvent) {
                hover = true
                repaint()
            }

            override fun mouseExited(e: MouseEvent) {
                hover = false
                repaint()
            }

            override fun mouseClicked(e: MouseEvent) {
                onClick()
            }
        })
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        if (selected) {
            g2.color = Color(0xE0, 0xF2, 0xFE)
            g2.fillRoundRect(0, 2, width - 4, height - 4, 10, 10)
            g2.color = CYAN
            g2.fillRoundRect(0, 8, 3, height - 16, 3, 3)
        } else if (hover) {
            g2.color = Color(0xF1, 0xF5, 0xF9)
            g2.fillRoundRect(0, 2, width - 4, height - 4, 10, 10)
        }
        val fg = if (selected) TX else TX2
        drawIcon(g2, 14, height / 2 - 7, fg)
        g2.font = if (selected) UI_B else UI
        g2.color = fg
        g2.drawString(label, 40, height / 2 + 4)
        g2.dispose()
    }

    private fun drawIcon(g2: Graphics2D, x: Int, y: Int, c: Color) {
        g2.color = c
        g2.stroke = BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        when (icon) {
            0 -> {
                g2.drawArc(x, y + 1, 14, 14, 0, 180)
                g2.drawLine(x + 7, y + 8, x + 11, y + 4)
            }
            1 -> {
                for (i in 0..2) {
                    val yy = y + i * 5
                    g2.fillOval(x, yy, 3, 3)
                    g2.drawLine(x + 5, yy + 1, x + 13, yy + 1)
                }
            }
            2 -> {
                g2.drawRect(x + 1, y + 1, 5, 5)
                g2.drawRect(x + 8, y + 1, 5, 5)
                g2.drawRect(x + 1, y + 8, 5, 5)
                g2.drawRect(x + 8, y + 8, 5, 5)
            }
            3 -> {
                g2.drawLine(x, y + 2, x + 14, y + 2)
                g2.drawLine(x, y + 7, x + 10, y + 7)
                g2.drawLine(x, y + 12, x + 12, y + 12)
            }
            4 -> {
                g2.drawOval(x + 1, y + 1, 12, 12)
                g2.fillOval(x + 6, y + 4, 2, 2)
                g2.drawLine(x + 7, y + 8, x + 7, y + 12)
            }
            else -> {
                g2.drawRoundRect(x + 2, y, 10, 14, 3, 3)
                g2.drawLine(x + 6, y + 11, x + 8, y + 11)
            }
        }
    }
}

private class CheckIcon(private val checked: Boolean) : Icon {
    override fun getIconWidth(): Int = 13
    override fun getIconHeight(): Int = 13

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        val g2 = g.create() as Graphics2D
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g2.color = if (checked) CYAN else Color(0xFF, 0xFF, 0xFF)
        g2.fillRoundRect(x, y, 12, 12, 4, 4)
        g2.color = if (checked) CYAN else BORDER
        g2.drawRoundRect(x, y, 12, 12, 4, 4)
        if (checked) {
            g2.stroke = BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g2.color = Color(0xFF, 0xFF, 0xFF)
            g2.drawLine(x + 3, y + 6, x + 5, y + 9)
            g2.drawLine(x + 5, y + 9, x + 9, y + 4)
        }
        g2.dispose()
    }
}

private class LevelCellRenderer : DefaultTableCellRenderer() {
    override fun getTableCellRendererComponent(
        table: JTable,
        value: Any?,
        isSelected: Boolean,
        hasFocus: Boolean,
        row: Int,
        column: Int
    ): Component {
        val component = super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column)
        if (!isSelected) {
            background = Color(0xFF, 0xFF, 0xFF)
            font = MONO
            foreground = levelColor(value?.toString() ?: "")
        }
        return component
    }
}
