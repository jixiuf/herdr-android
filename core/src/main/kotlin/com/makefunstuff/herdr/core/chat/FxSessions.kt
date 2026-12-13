package com.makefunstuff.herdr.core.chat

import com.makefunstuff.herdr.core.ssh.HerdrCommands.login
import com.makefunstuff.herdr.core.ssh.HerdrCommands.quote
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * fx's sessions, read through fx's own CLI rather than its session log: `fx sessions --live --json`
 * says which session a pid runs and `fx session <id> --json` gives its turns. Both take no lock, so
 * they work while fx has the session open, and the session log's own format stays fx's business.
 */
object FxSessions {
    private val Json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** A session an fx process has open: the pid it runs as, its state, the model saved with it, its sub-agents. */
    data class Live(val id: String, val pid: Long, val title: String, val state: String, val model: String?, val agents: List<Sub> = emptyList())

    /** A helper an fx agent started (`<id>/<name>`), and the helpers it started in turn. */
    data class Sub(val name: String, val address: String, val id: String, val state: String, val agents: List<Sub> = emptyList())

    /** One turn as fx shows it: what was asked, the tools it called, the files it touched, what it answered. */
    data class Turn(
        val user: String,
        val images: Int,
        val assistant: String?,
        val tools: List<Call>,
        val interrupted: Boolean,
        val files: List<String> = emptyList(),
        /** The turn as fx posed it: what it said before each batch of calls, in order. */
        val steps: List<Step> = emptyList(),
    )

    /** What fx said, then the tools it called, between one answer and the next. */
    data class Step(val assistant: String?, val calls: List<Call>)

    /** One tool a turn called. [arguments] is fx's `arguments_json`, as it was given. */
    data class Call(val id: String?, val name: String, val arguments: String?)

    /** The sessions fx has open now, in [cwd]'s workspace (`fx` reads the workspace from its folder). */
    fun liveCommand(cwd: String?): String = login(inFolder(cwd, "fx sessions --live --json"))

    /** The end of a session's own log, where the turn in progress streams (`assistant_running`, `tool_running`). */
    fun liveTailCommand(id: String): String =
        login("tail -n 400 \"\$HOME/.fx/sessions/v2/" + id.filter { it.isLetterOrDigit() || it == '_' || it == '-' } + "/log.jsonl\" 2>/dev/null")

    /** The turn fx is on now, as far as its log goes: what it said and the tools it ran, in order. */
    data class LiveTurn(val turn: Int, val items: List<ChatItem>)

    /** The turn in progress, read from the end of a session's log; null when that turn says nothing yet. */
    fun parseLiveTurn(log: String): LiveTurn? {
        val logItems = log.lineSequence()
            .mapNotNull { line -> runCatching { Json.parseToJsonElement(line).jsonObject }.getOrNull() }
            .filter { it.str("kind") == "item" }
            .toList()
        val turn = logItems.lastOrNull()?.let { (it["turn"] as? JsonPrimitive)?.content?.toIntOrNull() } ?: return null
        val inTurn = logItems.filter { (it["turn"] as? JsonPrimitive)?.content?.toIntOrNull() == turn }
        val out = mutableListOf<ChatItem>()
        val tools = LinkedHashMap<String, ChatItem.Tool>()
        val settled = HashSet<String>()
        // fx streams an answer as several notices and records the settled one after them.
        var streamingAt = -1
        var streamed: String? = null
        for (e in inTurn) {
            val seq = (e["seq"] as? JsonPrimitive)?.content ?: continue
            val data = e["data"] as? JsonObject
            when (e.str("type")) {
                // What was asked, while the turn runs: the CLI only carries it once the turn ends.
                "user" -> data?.str("text")?.takeIf { it.isNotBlank() }?.let {
                    val images = (data["images"] as? JsonArray)?.size ?: 0
                    out += ChatItem.User("fx-live-user", it, images)
                }
                "assistant" -> {
                    val text = data?.str("text")?.takeIf { it.isNotBlank() } ?: continue
                    streamed = (out.getOrNull(streamingAt) as? ChatItem.Agent)?.text
                    streamingAt = -1
                    if (streamed?.trim() != text.trim()) out += ChatItem.Agent("fx-live-$seq", text)
                }
                "assistant_running" -> {
                    val text = data?.str("text")?.takeIf { it.isNotBlank() } ?: continue
                    val at = streamingAt
                    if (at >= 0 && at < out.size && out[at] is ChatItem.Agent) {
                        out[at] = (out[at] as ChatItem.Agent).copy(text = text)
                    } else {
                        out += ChatItem.Agent("fx-live-$seq", text)
                        streamingAt = out.lastIndex
                    }
                }
                "tool_running", "tool_call" -> {
                    val call = data?.str("call_id")?.takeIf { it.isNotEmpty() } ?: continue
                    // A call is recorded when it starts and again when it runs: one row.
                    if (tools.containsKey(call)) continue
                    val name = data.str("tool_name")?.takeIf { it.isNotEmpty() } ?: continue
                    val tool = ChatItem.Tool(
                        id = "fx-live-tool-$call",
                        name = name,
                        summary = summaryOf(data.str("arguments_json"), name) ?: name,
                        input = data.str("arguments_json"),
                        state = ToolState.Running,
                    )
                    tools[call] = tool
                    out += tool
                }
                "tool_result" -> data?.str("call_id")?.let { settled += it }
            }
        }
        if (out.isEmpty()) return null
        // A call whose result landed is done, whatever order the records arrived in.
        val rows = out.map { item ->
            if (item is ChatItem.Tool && item.id.removePrefix("fx-live-tool-") in settled) item.copy(state = ToolState.Done) else item
        }
        return LiveTurn(turn, rows.takeLast(80))
    }

    /** The last [tail] finished turns of session [id]. The turn in progress isn't saved yet, so it isn't here. */
    fun detailCommand(cwd: String?, id: String, tail: Int = 200): String =
        login(inFolder(cwd, "fx session " + quote(id) + " --json --tail " + tail.coerceIn(1, 1000)))

    /** `fx` lives where the person's login shell looks (`~/.local/bin`), not where sshd's `PATH` does. */
    private fun inFolder(cwd: String?, command: String): String =
        if (cwd.isNullOrBlank()) command else "cd " + quote(cwd) + " && " + command

    /** What `fx sessions --live --json` printed; empty when it printed something else (no fx there, an older fx). */
    fun parseLive(out: String): List<Live> = runCatching {
        val obj = firstObject(out) ?: return emptyList()
        val sessions = obj["sessions"] as? JsonArray ?: return emptyList()
        sessions.mapNotNull { it as? JsonObject }.mapNotNull { o ->
            val id = o.str("id")?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            Live(
                id = id,
                pid = (o["pid"] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L,
                title = o.str("title").orEmpty(),
                state = o.str("state").orEmpty(),
                model = o.str("saved_model")?.takeIf { it.isNotEmpty() },
                agents = subs(o),
            )
        }
    }.getOrDefault(emptyList())

    /** What `fx session <id> --json` printed, one entry per finished turn; empty when it printed something else. */
    fun parseDetail(out: String): List<Turn> = runCatching {
        val obj = firstObject(out) ?: return emptyList()
        val history = obj["history"] as? JsonArray ?: return emptyList()
        history.mapNotNull { it as? JsonObject }.map { e ->
            val user = e["user"] as? JsonObject
            Turn(
                user = user?.str("text").orEmpty(),
                images = (user?.get("images") as? JsonArray)?.size ?: 0,
                assistant = e.str("assistant")?.takeIf { it.isNotBlank() },
                tools = steps(e).flatMap { it.calls },
                steps = steps(e),
                interrupted = e.str("kind") == "interrupted",
                files = files(e),
            )
        }
    }.getOrDefault(emptyList())

    /** fx's turns as the chat shows them: what was asked, the tools it called, then what it answered. */
    fun items(turns: List<Turn>): List<ChatItem> = buildList {
        turns.forEachIndexed { i, turn ->
            if (turn.user.isNotEmpty() || turn.images > 0) add(ChatItem.User("fx-$i-user", turn.user, turn.images))
            if (turn.steps.isEmpty()) {
                turn.tools.forEachIndexed { j, call -> add(toolItem("fx-$i-tool-$j", call)) }
            } else {
                turn.steps.forEachIndexed { j, step ->
                    // fx's own words between batches of calls: the thread a plain list of tools loses.
                    step.assistant?.takeIf { it.isNotBlank() }?.let { add(ChatItem.Agent("fx-$i-say-$j", it)) }
                    step.calls.forEachIndexed { k, call -> add(toolItem("fx-$i-tool-$j-$k", call)) }
                }
            }
            if (turn.interrupted) add(ChatItem.Notice("fx-$i-stop", "interrupted"))
            if (turn.files.isNotEmpty()) {
                val names = turn.files.take(4).joinToString(", ") { it.substringAfterLast('/') }
                val more = if (turn.files.size > 4) " and ${turn.files.size - 4} more" else ""
                add(ChatItem.Notice("fx-$i-files", "${turn.files.size} file${if (turn.files.size == 1) "" else "s"}: $names$more"))
            }
            turn.assistant?.let { add(ChatItem.Agent("fx-$i-agent", it)) }
        }
    }

    /** The helpers a session started, and theirs, as `fx sessions --live` nests them. */
    private fun subs(o: JsonObject): List<Sub> {
        val list = o["agents"] as? JsonArray ?: return emptyList()
        return list.mapNotNull { it as? JsonObject }.mapNotNull { a ->
            val name = a.str("name")?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            Sub(
                name = name,
                address = a.str("address")?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null,
                id = a.str("id").orEmpty(),
                state = a.str("state").orEmpty(),
                agents = subs(a),
            )
        }
    }

    /** The files a turn touched, as its execution lists them. */
    private fun files(e: JsonObject): List<String> {
        val list = ((e["execution"] as? JsonObject)?.get("files") as? JsonArray) ?: return emptyList()
        return list.mapNotNull { f ->
            (f as? JsonObject)?.str("path")?.takeIf { it.isNotBlank() }
        }.distinct()
    }

    /** The tools a turn called: `execution.tool_steps[].tool_calls[]`, and the one `tool_call` a turn may carry. */
    /** The turn's calls in order, each with what fx said just before it. */
    private fun steps(entry: JsonObject): List<Step> {
        val array = (entry["execution"] as? JsonObject)?.get("tool_steps") as? JsonArray ?: return emptyList()
        return array.mapNotNull { it as? JsonObject }.map { step ->
            Step(
                assistant = step.str("assistant"),
                calls = (step["tool_calls"] as? JsonArray).orEmpty().mapNotNull { c ->
                    (c as? JsonObject)?.let { o ->
                        val name = o.str("name")?.takeIf { n -> n.isNotEmpty() } ?: return@mapNotNull null
                        Call(o.str("id"), name, o.str("arguments_json"))
                    }
                },
            )
        }
    }

    private fun toolItem(id: String, call: Call) =
        ChatItem.Tool(id = id, name = call.name, summary = summary(call), input = call.arguments, state = ToolState.Done)

    private fun calls(entry: JsonObject): List<Call> {
        val out = LinkedHashMap<String, Call>()
        fun put(o: JsonObject) {
            val name = o.str("name")?.takeIf { it.isNotEmpty() } ?: return
            val id = o.str("id")
            out[id ?: "${out.size}:$name"] = Call(id, name, o.str("arguments_json"))
        }
        val steps = ((entry["execution"] as? JsonObject)?.get("tool_steps") as? JsonArray).orEmpty()
        for (step in steps) {
            val calls = ((step as? JsonObject)?.get("tool_calls") as? JsonArray).orEmpty()
            for (c in calls) (c as? JsonObject)?.let(::put)
        }
        (entry["tool_call"] as? JsonObject)?.let(::put)
        return out.values.toList()
    }

    /** The one line worth showing for a call: its command, path or query when its arguments name one. */
    private fun summary(call: Call): String = argumentsSummary(call.arguments) ?: call.name

    /** The one line worth showing for a tool call's arguments. */
    fun summaryOf(arguments: String?, name: String = ""): String? = argumentsSummary(arguments) ?: name.ifEmpty { null }

    private fun argumentsSummary(arguments: String?): String? {
        val call = Call(null, "", arguments)
        val args = arguments?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }
        val named = if (args == null) {
            null
        } else {
            listOf("command", "path", "query", "url", "pattern", "cmd")
                .firstNotNullOfOrNull { key -> (args[key] as? JsonPrimitive)?.takeIf { it.isString }?.content }
        }
        return named?.trim()?.lineSequence()?.firstOrNull()?.take(160)?.ifEmpty { null }
    }

    /** The JSON object the command printed, whole or behind a login shell's greeting. */
    private fun firstObject(out: String): JsonObject? {
        val text = out.trim()
        if (text.isEmpty()) return null
        runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()?.let { return it }
        val line = text.lineSequence().firstOrNull { it.startsWith("{") } ?: return null
        return runCatching { Json.parseToJsonElement(line).jsonObject }.getOrNull()
    }

    private fun JsonObject.str(key: String): String? =
        (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
}
