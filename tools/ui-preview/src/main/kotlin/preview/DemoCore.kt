// herdr-core's demo data: the terminals the Herdr desktop app keeps in herdr-core on devbox (next to
// classic herdr) and on mac-mini (the desktop app alone), as hc lists them.
package preview

import kotlinx.serialization.json.JsonObject
import preview.Demo.NOW

object DemoCore {
    /** devbox's Claude in the desktop app, asking to run a migration. */
    const val CLAUDE = "hc:t1"
    const val SHELL = "hc:t2"
    const val CODEX = "hc:t3"
    const val GOOSE = "hc:t6"

    private const val MIN = 60_000L
    private const val HOME = "/home/demo"

    private fun status(state: String, app: String, kind: String? = null, msg: String = "", title: String = "") =
        obj("state" to state, "app" to app, "kind" to kind, "msg" to msg.ifEmpty { null }, "title" to title.ifEmpty { null })

    private val PROMPT = "\u001b[1;32mdemo@devbox\u001b[0m:\u001b[1;34m~/src/herdr-android\u001b[0m$ "

    /** devbox's desktop app: herdr-android (review: Claude and a shell; docs: Codex; goose), notes (pi), and a dev server `hc run` started. */
    fun devbox(goose: Boolean = false, gooseBlocked: Boolean = false) = FakeCore(
        terminals = listOf(
            FakeCore.terminal(
                "t1", listOf("claude"), "$HOME/src/herdr-android", NOW - 50 * MIN, space = "sp1" to "herdr-android", tab = "tb1" to "review",
                status = status("blocked", "claude-code", kind = "permission", msg = "Run npm run db:migrate?"), statusMs = NOW - 2 * MIN,
                title = "Jobs migration", turn = 3,
            ),
            FakeCore.terminal("t2", listOf("zsh"), "$HOME/src/herdr-android", NOW - 49 * MIN, space = "sp1" to "herdr-android", tab = "tb1" to "review"),
            FakeCore.terminal(
                "t3", listOf("codex"), "$HOME/src/herdr-android", NOW - 30 * MIN, space = "sp1" to "herdr-android", tab = "tb2" to "docs",
                status = status("working", "codex", title = "Updating the README"), statusMs = NOW - 4 * MIN, turn = 1,
            ),
            FakeCore.terminal(
                "t4", listOf("pi"), "$HOME/notes", NOW - 20 * MIN, space = "sp2" to "notes", tab = "tb3" to "main",
                status = status("done", "pi", msg = "Summed up this week's notes"), statusMs = NOW - 6 * MIN, turn = 2,
            ),
            FakeCore.terminal("t5", listOf("npm", "run", "dev"), "$HOME/src/website", NOW - 10 * MIN, name = "website-dev", foreground = "node"),
        ) + if (goose) listOf(
            FakeCore.terminal(
                "t6", listOf("goose"), "$HOME/src/herdr-android", NOW - 8 * MIN, space = "sp1" to "herdr-android", tab = "tb4" to "goose",
                status = if (gooseBlocked) status("blocked", "goose", kind = "permission", msg = "Run npm run db:migrate?")
                else status("working", "goose", title = "Speed up /jobs"),
                statusMs = NOW - (if (gooseBlocked) 1 else 3) * MIN, title = "Speed up /jobs", turn = 2,
            ),
        ) else emptyList(),
        screens = mapOf(
            "t1" to Demo.resource("screen-claude-api.txt"),
            "t2" to PROMPT + "git status --short\n M app/src/main/kotlin/demo/herdr/data/Jobs.kt\n?? migrations/0042_jobs_created_at.sql\n" + PROMPT,
            "t3" to Demo.resource("screen-codex.txt"),
            "t4" to "Summed up this week's notes in notes/2026-w42.md.\n",
            "t5" to "\u001b[32m  VITE v6.2.0\u001b[0m  ready in 412 ms\n\n  ➜  Local:   http://localhost:5173/\n",
        ) + if (goose) mapOf("t6" to Demo.resource(if (gooseBlocked) "screen-goose-permission.txt" else "screen-goose.txt")) else emptyMap(),
        // The shell's history above its screen: a test run with one failure, then the fix's commit.
        histories = mapOf("t2" to shellHistory()),
        name = "devbox",
    )

    private fun shellHistory() = buildString {
        append(PROMPT + "./gradlew test\n")
        for (t in listOf("JobsTest", "JobQueueTest", "RetryPolicyTest", "SchedulerTest", "MigrationTest", "ApiRoutesTest", "AuthTest", "BillingTest")) {
            append("> Task :app:test $t\n")
            if (t == "MigrationTest") {
                append("$t > createdAtHasADefault() FAILED\n")
                append("    org.opentest4j.AssertionFailedError: expected: <now()> but was: <null>\n")
                append("        at app//demo.herdr.data.MigrationTest.createdAtHasADefault(MigrationTest.kt:42)\n")
            } else {
                append("$t > PASSED (${t.length * 7} tests)\n")
            }
        }
        append("\n41 tests completed, 1 failed\n\nFAILURE: Build failed with an exception.\n\n")
        append(PROMPT + "git commit -am \"Jobs: created_at defaults to now()\"\n")
        append("[review 3f1c2ab] Jobs: created_at defaults to now()\n 2 files changed, 9 insertions(+), 1 deletion(-)\n")
        for (i in 1..12) append(PROMPT + "\n")
    }

    /** mac-mini with the desktop app and no classic herdr: the website's Claude at work, Codex done. */
    fun mini() = FakeCore(
        terminals = listOf(
            FakeCore.terminal(
                "t1", listOf("claude"), "/Users/demo/src/website", NOW - 15 * MIN, space = "sp1" to "website", tab = "tb1" to "main",
                status = status("working", "claude-code", title = "Checking every link"), statusMs = NOW - 3 * MIN, turn = 1,
            ),
            FakeCore.terminal(
                "t2", listOf("codex"), "/Users/demo/src/website", NOW - 40 * MIN, space = "sp1" to "website", tab = "tb2" to "blog",
                status = status("done", "codex", title = "Draft of the release post"), statusMs = NOW - 9 * MIN, turn = 1,
            ),
        ),
        screens = mapOf("t1" to Demo.resource("screen-claude-app.txt"), "t2" to Demo.resource("screen-codex.txt")),
        name = "mac-mini",
    )

    /**
     * devbox's herdr-core, where Shepherdr 3 runs its agents (DemoV2.board()'s): each space's Assistant and the tasks'
     * workers, labelled as Shepherdr 3.1 labels them (`service/actions.ts`, herdr-task's), named as herdr-task names
     * a worker (`and-21-key-bar-layouts`).
     */
    fun shepherdr(): FakeCore {
        fun agent(address: String, space: String, task: String?, status: JsonObject, statusMs: Long, title: String, parent: String? = null, argv: String = "claude") =
            FakeCore.terminal(
                address, listOf(argv), if (task == null) "$HOME/src/$space" else "$HOME/.herdr/worktrees/$space/task-${task.substringAfter('-')}", NOW - 60 * MIN,
                name = task?.let { "${it.lowercase()}-" + title.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-') },
                status = status, statusMs = statusMs, title = title, turn = 1, parent = parent,
                labels = buildMap {
                    if (task == null) {
                        put("herdr.role", "coordinator")
                        put("herdr.coordinator.space", "sp-$space")
                        put("herdr.coordinator.tab", "tb-$space")
                        put("herdr.space", "sp-$space")
                        put("herdr.tab", "tb-$space")
                    } else {
                        put("herdr.agent", argv)
                        put("herdr.task", "home-demo-src-$space#${task.substringAfter('-')}")
                        put("herdr.task.space", "sp-$space")
                        put("herdr.coordinator", "tb-$space")
                    }
                    put("where", "$space / Assistant")
                },
            )
        return FakeCore(
            terminals = listOf(
                agent("t1", "herdr-android", null, status("done", "claude-code", msg = "Queued AND-22 after AND-19"), NOW - 12 * MIN, "herdr-android"),
                agent("t2", "herdr-android", "AND-21", status("blocked", "claude-code", kind = "question", msg = "Which key bar layout?"), NOW - 3 * MIN, "Key bar layouts", parent = "t1"),
                agent("t3", "herdr-android", "AND-24", status("blocked", "codex", kind = "question"), NOW - 5 * MIN, "Alert rules", parent = "t1", argv = "codex"),
                agent("t4", "herdr-android", "AND-19", status("working", "claude-code", msg = "Adding an index on jobs.created_at"), NOW - 1 * MIN, "Speed up /jobs on large tables", parent = "t1"),
                agent("t5", "herdr-android", "AND-20", status("done", "claude-code", msg = "Ready: PR #212"), NOW - 20 * MIN, "Quiet hours", parent = "t1"),
                agent("t6", "website", null, status("done", "claude-code"), NOW - 30 * MIN, "website"),
                agent("t7", "website", "AND-18", status("working", "claude-code", msg = "Merging"), NOW - 2 * MIN, "Blog layout", parent = "t6"),
            ),
            name = "devbox",
        )
    }
}

/** devbox runs Shepherdr 3: its board, and its agents in herdr-core beside classic herdr; no desktop app. */
fun SceneData.shepherdr3() {
    host(Demo.DEVBOX).shepherdr = DemoV2.board()
    host(Demo.DEVBOX).core = DemoCore.shepherdr()
    // AND-19's worker: its Claude Code's transcript, found from its process (FakeCore.terminal's pid).
    host(Demo.DEVBOX).transcripts += "4304" to Demo.resource("claude-api.jsonl")
}

/** Shepherdr answers chat [key] with "Can't find this conversation" (`notice: none`), as 3.1.2 did on a real machine. */
fun SceneData.lostChat(key: String) {
    val sh = host(Demo.DEVBOX).shepherdr!!
    sh.chats = sh.chats + (key to obj("key" to key, "messages" to kotlinx.serialization.json.JsonArray(emptyList()), "notice" to "none", "cli" to "claude"))
}

/**
 * [shepherdr3], with herdr-android's tabs as Shepherdr 3.1's tab bar has them: its Assistant's (`tb-herdr-android`)
 * and a Claude Code of its own beside it (`hc:t8`, tab `tb-and-claude`), stuck on a long test run: what the tab
 * menu acts on.
 */
fun SceneData.shepherdr3Tabs() {
    shepherdr3()
    host(Demo.DEVBOX).core!!.apply {
        terminals = terminals + FakeCore.terminal(
            "t8", listOf("claude"), "/home/demo/src/herdr-android", Demo.NOW - 90 * 60_000L,
            status = obj("state" to "working", "app" to "claude-code", "msg" to "Running the connected tests"), statusMs = Demo.NOW - 38 * 60_000L,
            title = "Connected tests", turn = 2,
            labels = mapOf("herdr.space" to "sp-herdr-android", "herdr.tab" to "tb-and-claude", "herdr.agent" to "claude", "where" to "herdr-android / Claude Code"),
        )
        screens = screens + ("t8" to Demo.resource("screen-claude-app.txt"))
    }
    host(Demo.DEVBOX).shepherdr!!.tabs(
        "sp-herdr-android",
        DemoV2.TAB_ASSISTANT,
        """[{"id":"tb-and-claude","name":"Claude Code","named":false,"term":"t:t8","cli":"claude","agent":"claude","state":"working","where":"~/src/herdr-android","prog":"Claude Code"}]""",
    )
}

/**
 * [shepherdr3], where the + menu's Terminal opens a shell (`hc:t9`) as a new tab of the space, as Shepherdr's window
 * does; AND-19's worker shows its screen in its terminal.
 */
fun SceneData.shepherdr3Terminals() {
    shepherdr3()
    val core = host(Demo.DEVBOX).core!!
    core.screens = core.screens + ("t1" to Demo.resource("screen-claude-app.txt")) + ("t4" to Demo.resource("screen-claude-api.txt"))
    host(Demo.DEVBOX).shepherdr!!.onNewTerminal = { place ->
        val prompt = "\u001b[1;32mdemo@devbox\u001b[0m:\u001b[1;34m~/src/herdr-android\u001b[0m$ "
        core.create(
            FakeCore.terminal(
                "t9", listOf("zsh"), "/home/demo/src/herdr-android", Demo.NOW,
                labels = mapOf("herdr.space" to place, "herdr.tab" to "tb-shell", "where" to "herdr-android / Terminal"),
            ),
            screen = prompt,
        )
    }
}

/** devbox runs the desktop app's herdr-core next to classic herdr; mac-mini runs only the desktop app. */
fun SceneData.desktopApp(goose: Boolean = false, gooseBlocked: Boolean = false) {
    host(Demo.DEVBOX).core = DemoCore.devbox(goose, gooseBlocked)
    // The docs tab's Codex has its transcript; the review tab's Claude hasn't written one the app finds, so its chat is its screen.
    host(Demo.DEVBOX).transcripts += "4303" to Demo.resource("codex-readme.jsonl")
    if (goose) host(Demo.DEVBOX).goose += "/home/demo/src/herdr-android" to Demo.resource("goose-app.jsonl")
    host(Demo.MINI).apply {
        refuse = null
        classic = false
        core = DemoCore.mini()
    }
}
