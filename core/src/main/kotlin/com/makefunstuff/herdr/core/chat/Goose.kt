package com.makefunstuff.herdr.core.chat

import com.makefunstuff.herdr.core.api.AgentSessionRef
import com.makefunstuff.herdr.core.ssh.HerdrCommands.quote
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Goose (the CLI, `goose`) keeps its sessions in one SQLite database, not a transcript file per
 * session: `<data_dir>/sessions/sessions.db` (WAL). A session is found from goose's own arguments
 * when its terminal is known ([sessionOf]), else as the newest session in the agent's folder.
 * [READ] streams the session's newest messages as JSON lines (`@@rows`), polled every second, the
 * way the app follows any other agent's transcript.
 */
object Goose {
    const val AGENT = "goose"

    /** The header a goose transcript stream starts with: `@@rows <cut 0|1> <database>`. */
    const val ROWS = "@@rows "

    /**
     * The session a goose process in [cwd] reads: its `--resume` with `--session-id` names the
     * session id, with `-n`/`--name` the session's name (or id), and on its own the most recently
     * used session; without `--resume`, a new session is made in the folder (the newest there).
     * Null for `--no-session`, which stores nothing.
     */
    fun sessionOf(argv: List<String>, cwd: String): AgentSessionRef? {
        var resume = false
        var name: String? = null
        var id: String? = null
        var i = 0
        while (i < argv.size) {
            val a = argv[i]
            when {
                a == "--no-session" -> return null
                a == "--resume" || a == "-r" -> resume = true
                a == "--fork" -> resume = true
                a == "--session-id" || a == "--id" -> { id = argv.getOrNull(++i); }
                a.startsWith("--session-id=") -> id = a.substringAfter('=')
                a.startsWith("--id=") -> id = a.substringAfter('=')
                a == "--name" || a == "-n" -> { name = argv.getOrNull(++i); }
                a.startsWith("--name=") -> name = a.substringAfter('=')
            }
            i++
        }
        fun ref(kind: String, value: String) = AgentSessionRef(AGENT, kind, value, "herdr-core")
        if (resume) {
            id?.takeIf { it.isNotBlank() }?.let { return ref("id", it) }
            name?.takeIf { it.isNotBlank() }?.let { return ref("name", it) }
            // `goose --resume` with no identifier resumes the most recently used session.
            return ref("latest", cwd.ifBlank { "." })
        }
        // A new session (named or not) is stored with this folder as its working dir; it is the newest one there.
        return cwd.takeIf { it.isNotBlank() }?.let { ref("cwd", it) }
    }

    /**
     * The shell command that streams [ref]'s messages, run by [TranscriptFollower]. [bytes] is
     * unused: the reader always starts from the newest rows.
     */
    fun command(ref: AgentSessionRef, @Suppress("UNUSED_PARAMETER") bytes: Int): String =
        "sh -c " + quote(READ) + " herdr-goose " + quote(ref.kind) + " " + quote(ref.value)

    /**
     * The database path resolution goose itself uses (`goose info` prints it): `$GOOSE_PATH_ROOT/data`
     * when absolute, `%APPDATA%\Block\goose\data` on Windows, else
     * `${XDG_DATA_HOME:-~/.local/share}/goose` (Linux and macOS). Reads through `sqlite3` when
     * installed, else Python's `sqlite3`, read-only. Polls every second for new message rows and
     * prints each as `{"id":…,"role":…,"content":[…],"metadata":{…}}`, ordered by
     * `(created_timestamp, id)`; the first header's `cut` says there were more than 400 messages.
     * For a session found by name or folder, ends when the newest such session changes (the app
     * follows the new one); closes when stdin closes, as the SSH channel does when the chat closes.
     */
    internal val READ = """
        kind="${'$'}1"; value="${'$'}2"
        case "${'$'}{GOOSE_PATH_ROOT:-}" in
          /*) root="${'$'}GOOSE_PATH_ROOT/data" ;;
          *)
            case "${'$'}(uname -s 2>/dev/null)" in
              MINGW*|MSYS*|CYGWIN*) root="${'$'}{APPDATA:-${'$'}HOME/AppData/Roaming}/Block/goose/data" ;;
              *) root="${'$'}{XDG_DATA_HOME:-${'$'}HOME/.local/share}/goose" ;;
            esac ;;
        esac
        db="${'$'}root/sessions/sessions.db"
        [ -f "${'$'}db" ] || { echo "@@missing"; exit 0; }
        dbx="${'$'}db"
        case "${'$'}(uname -s 2>/dev/null)" in
          MINGW*|MSYS*|CYGWIN*) dbx="${'$'}(cygpath -m "${'$'}db" 2>/dev/null || printf '%s' "${'$'}db")" ;;
        esac
        if command -v sqlite3 >/dev/null 2>&1; then
          backend=sqlite3
        elif command -v python3 >/dev/null 2>&1; then
          backend=python3
        elif command -v python >/dev/null 2>&1; then
          backend=python
        else
          echo "@@missing"; exit 0
        fi
        sqlq() {
          if [ "${'$'}backend" = sqlite3 ]; then
            sqlite3 -readonly -batch -noheader -list -cmd ".timeout 2000" "${'$'}dbx" "${'$'}1" 2>/dev/null
          else
            "${'$'}backend" -c 'import sqlite3,sys
try:
    c=sqlite3.connect("file:"+sys.argv[1].replace("?","%3f").replace("#","%23"),uri=True,timeout=2)
    for r in c.execute(sys.argv[2]):
        print("\t".join("" if v is None else str(v) for v in r))
except Exception:
    pass' "${'$'}dbx" "${'$'}1" 2>/dev/null
          fi
        }
        q() { printf '%s' "${'$'}1" | sed "s/'/''/g"; }
        resolve() {
          sid=""
          case "${'$'}kind" in
            id) v=${'$'}(q "${'$'}value"); sid=${'$'}(sqlq "SELECT id FROM sessions WHERE id = '${'$'}v' LIMIT 1") ;;
            name) v=${'$'}(q "${'$'}value"); sid=${'$'}(sqlq "SELECT id FROM sessions WHERE (name = '${'$'}v' OR id = '${'$'}v') ORDER BY updated_at DESC, id DESC LIMIT 1") ;;
            latest) sid=${'$'}(sqlq "SELECT id FROM sessions WHERE session_type = 'user' ORDER BY updated_at DESC, id DESC LIMIT 1") ;;
            cwd) v=${'$'}(q "${'$'}value"); sid=${'$'}(sqlq "SELECT id FROM sessions WHERE session_type = 'user' AND (parent_session_id IS NULL OR parent_session_id = '') AND archived_at IS NULL AND rtrim(working_dir, '/') = rtrim('${'$'}v', '/') ORDER BY updated_at DESC, id DESC LIMIT 1") ;;
            *) v=${'$'}(q "${'$'}value"); sid=${'$'}(sqlq "SELECT id FROM sessions WHERE id = '${'$'}v' LIMIT 1") ;;
          esac
        }
        # Stop when the app closes the channel (stdin sees EOF), as the file follower's cat does.
        # fd 3 keeps the channel's stdin: a background job would otherwise get /dev/null.
        exec 3<&0
        watch=""
        cleanup() { [ -n "${'$'}watch" ] && kill "${'$'}watch" 2>/dev/null; exec 3<&-; }
        trap cleanup EXIT
        ( cat <&3 > /dev/null 2>&1; kill -TERM "${'$'}${'$'}" 2>/dev/null ) &
        watch=${'$'}!
        resolve
        if [ -z "${'$'}sid" ]; then echo "@@missing"; exit 0; fi
        last=0; first=1
        while :; do
          if [ "${'$'}kind" != id ]; then
            old="${'$'}sid"
            resolve
            [ -n "${'$'}sid" ] || exit 0
            [ "${'$'}sid" = "${'$'}old" ] || exit 0
          fi
          sidv=${'$'}(q "${'$'}sid")
          if [ "${'$'}first" = 1 ]; then
            total=${'$'}(sqlq "SELECT COUNT(*) FROM messages WHERE session_id = '${'$'}sidv'")
            case "${'$'}total" in ''|*[!0-9]*) total=0 ;; esac
            cut=0; [ "${'$'}total" -gt 400 ] && cut=1
            echo "@@rows ${'$'}cut ${'$'}db"
          fi
          out=${'$'}(sqlq "SELECT '{\"id\":' || id || ',\"role\":' || json_quote(role) || ',\"content\":' || content_json || ',\"metadata\":' || coalesce(nullif(metadata_json, ''), '{}') || '}' FROM (SELECT id, role, content_json, metadata_json, created_timestamp FROM messages WHERE session_id = '${'$'}sidv' AND id > ${'$'}last ORDER BY id DESC LIMIT 400) ORDER BY created_timestamp, id")
          if [ -n "${'$'}out" ]; then
            printf '%s\n' "${'$'}out"
            last=${'$'}(printf '%s\n' "${'$'}out" | tail -n 1 | sed -n 's/^{"id":\([0-9][0-9]*\),.*/\1/p')
            [ -n "${'$'}last" ] || last=0
          fi
          first=0
          sleep 1
        done
    """.trimIndent()
}

/**
 * Goose's conversation as rows of its SQLite database (one JSON object per message): its content
 * blocks (`text`, `thinking`, `toolRequest`, `toolResponse`, `error`) and metadata (`userVisible`,
 * `compactionSummary`, `inference`, `usage`). Tools arrive as requests and finish with a
 * `toolResponse` in a later user message.
 */
class GooseTranscript : Transcript() {
    override fun read(obj: JsonObject) {
        val id = (obj["id"] as? JsonPrimitive)?.contentOrNull ?: return
        val metadata = obj.obj("metadata") ?: JsonObject(emptyMap())
        meter(metadata)
        if (metadata["userVisible"]?.let { (it as? JsonPrimitive)?.contentOrNull } == "false") return
        val content = obj.arr("content") ?: return
        val blocks = content.filterIsInstance<JsonObject>()
        if (metadata.bool("compactionSummary")) {
            put(ChatItem.Notice(id, "Conversation compacted"))
            return
        }
        when (obj.str("role")) {
            "user" -> user(id, blocks)
            "assistant" -> assistant(id, blocks)
        }
    }

    private fun meter(metadata: JsonObject) {
        metadata.obj("inference")?.let { inf ->
            val model = inf.str("resolvedModel")?.takeIf { it.isNotBlank() } ?: inf.str("requestedModel")?.takeIf { it.isNotBlank() }
            if (model != null) model(model)
        }
        metadata.obj("usage")?.let { u ->
            val input = u.count("inputTokens")
            val used = if (input > 0) input else u.count("cacheReadTokens") + u.count("cacheWriteTokens")
            if (used > 0) filled(used)
        }
    }

    private fun user(rowId: String, blocks: List<JsonObject>) {
        val texts = mutableListOf<String>()
        var images = 0
        for (block in blocks) {
            when (block.str("type")) {
                "text" -> texts += block.str("text").orEmpty()
                "image", "document" -> images++
                "toolResponse" -> {
                    val callId = block.str("id") ?: continue
                    block.obj("toolResult")?.let { finishTool(callId, it) }
                }
                "error" -> block.str("message")?.trim()?.takeIf { it.isNotEmpty() }?.let { put(ChatItem.Notice("$rowId/error", it)) }
            }
        }
        val text = texts.joinToString("\n").trim()
        if ((text.isNotEmpty() || images > 0) && !isInjected(text)) {
            settleTools()
            put(ChatItem.User(rowId, text, images))
        }
    }

    private fun assistant(rowId: String, blocks: List<JsonObject>) {
        blocks.forEachIndexed { i, block ->
            when (block.str("type")) {
                "text" -> block.str("text")?.trim()?.takeIf { it.isNotEmpty() }?.let { put(ChatItem.Agent("$rowId/$i", it)) }
                "thinking" -> thought("$rowId/$i", block.str("thinking"))
                "toolRequest" -> toolRequest(block)
                "toolResponse" -> block.str("id")?.let { id -> block.obj("toolResult")?.let { finishTool(id, it) } }
                "error" -> block.str("message")?.trim()?.takeIf { it.isNotEmpty() }?.let { put(ChatItem.Notice("$rowId/$i", it)) }
            }
        }
    }

    private fun toolRequest(block: JsonObject) {
        val callId = block.str("id") ?: return
        val call = block.obj("toolCall") ?: return
        val status = call.str("status")
        val value = call.obj("value")
        if (status == "error" || value == null) {
            val why = call.str("error") ?: call.str("error_data") ?: textOf(call["error_data"]).ifBlank { null }
            put(ChatItem.Tool(callId, "tool", why?.trim().orEmpty().ifEmpty { "The tool call failed" }, state = ToolState.Failed))
            return
        }
        val name = value.str("name").orEmpty()
        val args = value.obj("arguments") ?: JsonObject(emptyMap())
        put(
            ChatItem.Tool(
                callId, name, ToolSummary.of(name, args), ToolSummary.detail(args),
                diffs = EditCalls.of(name, args).orEmpty(),
            ),
        )
    }

    private fun finishTool(callId: String, result: JsonObject) {
        if (result.str("status") == "error") {
            val output = result.str("error") ?: textOf(result["error_data"]).ifBlank { null }
            finishTool(callId, output?.trim(), true)
            return
        }
        when (val value = result["value"]) {
            is JsonArray -> finishTool(callId, textOf(value).trim().ifBlank { null }, false)
            is JsonObject -> {
                val structured = value.obj("structuredContent") ?: value.obj("structured_content")
                val exit = structured?.let { exitCode(it["exit_code"] ?: it["exitCode"]) }
                val failed = value.bool("isError") || (exit != null && exit != 0)
                val content = textOf(value["content"]).trim()
                val output = content.ifBlank {
                    structured?.let { s ->
                        listOf(s.str("stdout").orEmpty(), s.str("stderr").orEmpty())
                            .filter { it.isNotBlank() }.joinToString("\n").trim()
                    }.orEmpty()
                }.ifBlank { null }
                finishTool(callId, output, failed)
            }
            else -> finishTool(callId, textOf(value).trim().ifBlank { null }, false)
        }
    }

    private fun exitCode(value: JsonElement?): Int? =
        (value as? JsonPrimitive)?.takeIf { !it.isString }?.contentOrNull?.toDoubleOrNull()?.toInt()
}
