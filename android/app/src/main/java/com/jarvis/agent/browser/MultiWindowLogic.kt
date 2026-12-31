package com.jarvis.agent.browser

/**
 * Up-to-6 on-screen panes for Saif's multi-screen browser workspace.
 * A pane is either a live in-app WebView tab (WEB) or a phone-app tile (APP):
 * stock Android does not let one app embed another app's live UI inside its
 * own window, so APP panes show an honest app readout + one-tap launch/switch.
 *
 * Pure deterministic logic — JVM-testable, zero Brain tokens.
 */
object MultiWindowLogic {
    const val MAX_PANES = 6

    enum class Kind { WEB, APP }

    data class Pane(
        val id: String,
        val kind: Kind,
        val title: String,
        val url: String = "",
        val app: String = "",
        val expanded: Boolean = false
    )

    data class Rect(val x: Int, val y: Int, val w: Int, val h: Int)

    sealed class Command {
        data class OpenGrid(val query: String = "") : Command()
        data class AddWeb(val url: String, val title: String = "") : Command()
        data class AddApp(val app: String) : Command()
        data class Expand(val target: String) : Command()
        data class Shrink(val target: String = "") : Command()
        data class Tile : Command()
        data class Close(val target: String = "") : Command()
        data class Switch(val target: String) : Command()
    }

    val gridRx = Regex("""^(?:multi[\s-]?screen|screen\s+grid|grid\s+view|saare\s+screens?|sab\s+screens?)(?:\s+(?:kholo|khol\s+do|dikhao|open|show))?$""", RegexOption.IGNORE_CASE)
    val addWebRx = Regex(
        """^(?:naya\s+screen|new\s+screen|screen\s+kholo|screen\s+khol\s+do|another\s+screen|ek\s+aur\s+screen|screen\s+jodo|screen\s+add)\s+(.+)$|^(.+?)\s+(?:ko\s+)?screen\s+me\s+(?:kholo|khol\s+do|jodo|add\s+karo)$""",
        RegexOption.IGNORE_CASE
    )
    val addAppRx = Regex(
        """^(?:app\s+screen|phone\s+app\s+screen|app\s+jodo)\s+(.+)$|^(.+?)\s+(?:ko\s+)?(?:app\s+screen|screen\s+me\s+jodo)$""",
        RegexOption.IGNORE_CASE
    )
    val expandRx = Regex("""^screen\s+(?:expand|full|bada\s+karo|maximize)(?:\s+(.+))?$""", RegexOption.IGNORE_CASE)
    val shrinkRx = Regex("""^(?:screen\s+shrink|screen\s+chhota\s+karo|sab\s+screens?\s+chhote\s+karo|screen\s+minimize)$""", RegexOption.IGNORE_CASE)
    val closePaneRx = Regex("""^screen\s+(?:band\s+karo|close|hatao)(?:\s+(.+))?$""", RegexOption.IGNORE_CASE)
    val switchRx = Regex("""^screen\s+(?:switch|select|use\s+karo)\s+(.+)$""", RegexOption.IGNORE_CASE)

    fun parseVoice(prompt: String): Command? {
        val p = prompt.trim()
        if (gridRx.matches(p)) return Command.OpenGrid()
        addAppRx.matchEntire(p)?.let { m ->
            val app = (m.groupValues[1].ifBlank { m.groupValues[2] }).trim()
            if (app.length in 2..60) return Command.AddApp(app)
        }
        addWebRx.matchEntire(p)?.let { m ->
            val target = (m.groupValues[1].ifBlank { m.groupValues[2] }).trim()
            if (target.length >= 2) return Command.AddWeb(target)
        }
        expandRx.matchEntire(p)?.let { return Command.Expand(it.groupValues[1].trim()) }
        if (shrinkRx.matches(p)) return Command.Shrink()
        closePaneRx.matchEntire(p)?.let { return Command.Close(it.groupValues[1].trim()) }
        switchRx.matchEntire(p)?.let { return Command.Switch(it.groupValues[1].trim()) }
        return null
    }

    private fun nextId(panes: List<Pane>): String {
        val used = panes.map { it.id }.toSet()
        for (i in 1..MAX_PANES) if ("w$i" !in used) return "w$i"
        return "w${panes.size + 1}"
    }

    fun find(panes: List<Pane>, target: String): Pane? {
        val q = target.trim()
        if (q.isBlank()) return panes.firstOrNull { it.expanded } ?: panes.lastOrNull()
        val num = q.removePrefix("#").removePrefix("w").toIntOrNull()
        return panes.firstOrNull { num != null && (it.id == "w$num" || it.id == q) }
            ?: panes.firstOrNull { it.title.contains(q, true) || it.url.contains(q, true) || it.app.contains(q, true) }
    }

    fun open(panes: List<Pane>, pane: Pane): Pair<List<Pane>, String> {
        val dup = panes.firstOrNull { p ->
            (pane.kind == Kind.WEB && p.kind == Kind.WEB && pane.url.isNotBlank() && p.url == pane.url) ||
                (pane.kind == Kind.APP && p.kind == Kind.APP && p.app.equals(pane.app, true))
        }
        if (dup != null) return panes to "Screen '${dup.title.take(50)}' pehle se khula hai — usko select kar raha hoon."
        if (panes.size >= MAX_PANES) return panes to "Max $MAX_PANES screens ek saath khul sakte hain. Pehle ek band karo: 'screen band karo <n>'."
        val added = pane.copy(id = nextId(panes), expanded = false)
        return (panes + added) to "${added.id.toUpperCase()}: '${added.title.take(60)}' screen jod diya (${panes.size + 1}/$MAX_PANES)."
    }

    fun expand(panes: List<Pane>, target: String): Pair<List<Pane>, String> {
        val pane = find(panes, target) ?: return panes to "Screen '$target' nahi mila."
        val next = panes.map { it.copy(expanded = it.id == pane.id) }
        return next to "${pane.id.toUpperCase()} ('${pane.title.take(50)}') full screen."
    }

    fun shrink(panes: List<Pane>, target: String = ""): Pair<List<Pane>, String> {
        if (target.isBlank()) return panes.map { it.copy(expanded = false) } to "Sab screens chhote karke grid me la diye."
        val pane = find(panes, target) ?: return panes to "Screen '$target' nahi mila."
        return panes.map { if (it.id == pane.id) it.copy(expanded = false) else it } to
            "${pane.id.toUpperCase()} wapas grid me."
    }

    fun close(panes: List<Pane>, target: String = ""): Pair<List<Pane>, String> {
        val pane = find(panes, target) ?: return panes to "Koi screen nahi mili band karne ke liye."
        val next = panes.filterNot { it.id == pane.id }
        return next to "${pane.id.toUpperCase()} ('${pane.title.take(50)}') band kar diya (${next.size}/$MAX_PANES)."
    }

    fun switchTo(panes: List<Pane>, target: String): Pair<List<Pane>, String> {
        val pane = find(panes, target) ?: return panes to "Screen '$target' nahi mila."
        return panes.map { it.copy(expanded = it.id == pane.id) } to "${pane.id.toUpperCase()} ('${pane.title.take(50)}') front par la diya."
    }

    /** Pure grid geometry: 1 full, 2 split, 3 master-detail, 4 = 2x2, 5-6 = 2x3. */
    fun layout(panes: List<Pane>, width: Int, height: Int, headerPx: Int): Map<String, Rect> {
        if (panes.isEmpty() || width <= 0 || height <= 0) return emptyMap()
        val expanded = panes.firstOrNull { it.expanded }
        if (expanded != null) {
            val rest = panes.filter { it.id != expanded.id }
            val strip = if (rest.isEmpty()) 0 else (52 * (headerPx / 38f)).toInt().coerceIn(48, 96)
            val map = mutableMapOf(expanded.id to Rect(0, 0, width, (height - strip).coerceAtLeast(headerPx + 1)))
            if (rest.isNotEmpty()) {
                val cw = width / rest.size
                rest.forEachIndexed { i, p ->
                    map[p.id] = Rect(i * cw, height - strip, if (i == rest.lastIndex) width - i * cw else cw, strip)
                }
            }
            return map
        }
        val n = panes.size
        val cells: List<Rect> = when {
            n == 1 -> listOf(Rect(0, 0, width, height))
            n == 2 -> listOf(Rect(0, 0, width / 2, height), Rect(width / 2, 0, width - width / 2, height))
            n == 3 -> listOf(
                Rect(0, 0, width / 2, height),
                Rect(width / 2, 0, width - width / 2, height / 2),
                Rect(width / 2, height / 2, width - width / 2, height - height / 2)
            )
            n == 4 -> listOf(
                Rect(0, 0, width / 2, height / 2),
                Rect(width / 2, 0, width - width / 2, height / 2),
                Rect(0, height / 2, width / 2, height - height / 2),
                Rect(width / 2, height / 2, width - width / 2, height - height / 2)
            )
            else -> {
                val rows = 3
                val cols = 2
                val rh = height / rows
                val cw = width / cols
                (0 until 6).map { i ->
                    val r = i / cols; val c = i % cols
                    Rect(c * cw, r * rh, if (c == cols - 1) width - c * cw else cw, if (r == rows - 1) height - r * rh else rh)
                }
            }
        }
        return panes.take(n).zip(cells.take(n)).associate { (p, r) -> p.id to r }
    }

    /** Single deterministic transition for voice, Brain tools and UI controls. */
    fun apply(panes: List<Pane>, command: Command): Pair<List<Pane>, String> = when (command) {
        is Command.OpenGrid -> {
            val (p, m) = shrink(panes)
            if (p.isEmpty()) open(p, Pane("w1", Kind.WEB, "Marcus Browser", JarvisBrowserResolver.HOME_URL)) else p to m
        }
        is Command.AddWeb -> {
            val url = JarvisBrowserResolver.resolve(command.url)
            val title = command.title.ifBlank { command.url.take(40) }
            open(panes, Pane("new", Kind.WEB, title, url))
        }
        is Command.AddApp -> open(panes, Pane("new", Kind.APP, command.app.take(60), app = command.app.take(60)))
        is Command.Expand -> expand(panes, command.target)
        is Command.Shrink -> shrink(panes, command.target)
        is Command.Tile -> shrink(panes)
        is Command.Close -> close(panes, command.target)
        is Command.Switch -> switchTo(panes, command.target)
    }

    fun summary(panes: List<Pane>): String {
        if (panes.isEmpty()) return "Abhi koi screen khula nahi hai. 'multi screen kholo' ya 'naya screen <url>' bolo."
        return "Multi-screen (${panes.size}/$MAX_PANES):\n" + panes.joinToString("\n") { p ->
            val mark = if (p.expanded) " [FULL]" else ""
            "- ${p.id.toUpperCase()}$mark ${p.kind.name}: ${p.title.take(60)}" +
                if (p.kind == Kind.WEB) " (${p.url.take(80)})" else " (app: ${p.app.take(40)})"
        }
    }
}
