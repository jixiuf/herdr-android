package com.makefunstuff.herdr.core

import com.makefunstuff.herdr.core.api.AgentSessionRef
import com.makefunstuff.herdr.core.chat.BlockedPrompt
import com.makefunstuff.herdr.core.chat.ChatItem
import com.makefunstuff.herdr.core.chat.Goose
import com.makefunstuff.herdr.core.chat.GooseTranscript
import com.makefunstuff.herdr.core.chat.OptionRole
import com.makefunstuff.herdr.core.chat.ToolState
import com.makefunstuff.herdr.core.chat.TranscriptFollower
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GooseTest {
    @Test
    fun sessionFromItsOwnArguments() {
        fun of(vararg argv: String, cwd: String = "/home/demo/src/app") = Goose.sessionOf(argv.toList(), cwd)
        assertEquals(AgentSessionRef("goose", "id", "20260101_120000", "herdr-core"), of("goose", "session", "--resume", "--session-id", "20260101_120000"))
        assertEquals("20260101_120000", of("goose", "--resume", "--session-id=20260101_120000")!!.value)
        assertEquals(AgentSessionRef("goose", "name", "fix-login", "herdr-core"), of("goose", "session", "-r", "-n", "fix-login"))
        assertEquals("fix-login", of("goose", "--resume", "--name=fix-login")!!.value)
        // --resume alone resumes the latest session; no flags starts a new one in the folder.
        assertEquals("latest", of("goose", "--resume")!!.kind)
        assertEquals(AgentSessionRef("goose", "cwd", "/home/demo/src/app", "herdr-core"), of("goose"))
        assertEquals(AgentSessionRef("goose", "cwd", "/home/demo/src/app", "herdr-core"), of("goose", "session", "-n", "new-one"))
        // --no-session stores nothing.
        assertNull(of("goose", "--no-session"))
    }

    @Test
    fun readsItsRows() {
        val t = GooseTranscript()
        listOf(
            """{"id":1,"role":"user","content":[{"type":"text","text":"Fix the failing test"}],"metadata":{"userVisible":true,"agentVisible":false}}""",
            """{"id":2,"role":"assistant","content":[{"type":"thinking","thinking":"Thinking about it","signature":""},{"type":"text","text":"Looking at the test."},{"type":"toolRequest","id":"call-1","toolCall":{"status":"success","value":{"name":"developer__edit","arguments":{"path":"/repo/a.kt","before":"old","after":"new"}}}},{"type":"toolRequest","id":"call-2","toolCall":{"status":"success","value":{"name":"shell","arguments":{"command":"npm test"}}}}],"metadata":{"userVisible":true,"agentVisible":true,"inference":{"provider":"anthropic","requestedModel":"claude-sonnet-4-5","resolvedModel":"claude-sonnet-4-5"},"usage":{"inputTokens":124896,"cacheReadTokens":124032,"totalTokens":125269}}}""",
            """{"id":3,"role":"user","content":[{"type":"toolResponse","id":"call-1","toolResult":{"status":"success","value":{"resultType":"complete","content":[{"type":"text","text":"Edited /repo/a.kt"}]}}}],"metadata":{"userVisible":true}}""",
            """{"id":4,"role":"user","content":[{"type":"toolResponse","id":"call-2","toolResult":{"status":"success","value":{"resultType":"complete","content":[{"type":"text","text":"1 failed"}],"structuredContent":{"stdout":"1 failed","exit_code":2}}}}],"metadata":{"userVisible":true}}""",
            """{"id":5,"role":"assistant","content":[{"type":"toolRequest","id":"call-3","toolCall":{"status":"success","value":{"name":"write","arguments":{"path":"/repo/b.kt","content":"package demo"}}}}],"metadata":{"userVisible":true}}""",
            """{"id":6,"role":"user","content":[{"type":"toolResponse","id":"call-3","toolResult":{"status":"error","error":"No such folder"}}],"metadata":{"userVisible":true}}""",
            """{"id":7,"role":"user","content":[{"type":"text","text":"Summary of the conversation"}],"metadata":{"userVisible":true,"compactionSummary":true}}""",
            """{"id":8,"role":"user","content":[{"type":"text","text":"hidden"}],"metadata":{"userVisible":false}}""",
            """{"id":9,"role":"user","content":[{"type":"text","text":"<system-reminder>injected</system-reminder>"}],"metadata":{"userVisible":true}}""",
        ).forEach(t::feed)
        val items = t.items()
        assertEquals("Fix the failing test", (items[0] as ChatItem.User).text)
        assertEquals("Thinking about it", (items[1] as ChatItem.Reasoning).text)
        assertEquals("Looking at the test.", (items[2] as ChatItem.Agent).text)
        val edit = items[3] as ChatItem.Tool
        assertEquals("developer__edit", edit.name)
        assertEquals("/repo/a.kt", edit.summary)
        assertEquals(ToolState.Done, edit.state)
        assertEquals("Edited /repo/a.kt", edit.output)
        val f = edit.diffs.single()
        assertEquals("/repo/a.kt", f.path)
        assertEquals(1, f.removed)
        assertEquals(1, f.added)
        val shell = items[4] as ChatItem.Tool
        assertEquals("npm test", shell.summary)
        assertEquals(ToolState.Failed, shell.state)
        assertEquals("1 failed", shell.output)
        val write = items[5] as ChatItem.Tool
        assertEquals("/repo/b.kt", write.summary)
        assertEquals(ToolState.Failed, write.state)
        assertEquals("No such folder", write.output)
        assertEquals(1, write.diffs.single().added)
        assertTrue((items[6] as ChatItem.Notice).text.contains("compacted"))
        assertEquals(7, items.size)
        assertEquals("Sonnet 4.5", t.use!!.title)
        assertEquals(124896L, t.use!!.used)
        assertEquals(200_000L, t.use!!.window)
    }

    @Test
    fun goosePermissionIsCliclackMenu() {
        val screen = javaClass.getResource("/screens/goose-permission.txt")!!.readText()
        val p = assertNotNull(BlockedPrompt.parse(screen))
        assertEquals("Goose would like to call the above tool, do you allow?", p.question)
        assertEquals(listOf("Allow", "Always Allow", "Deny", "Cancel"), p.options.map { it.label })
        assertEquals(listOf("Allow the tool call once", null, null, null), p.options.map { it.description })
        assertEquals(0, p.selected)
        assertEquals(listOf(OptionRole.Yes, OptionRole.Always, OptionRole.No, OptionRole.No), p.options.indices.map { p.role(it) })
        assertEquals(0, p.approveIndex)
        assertEquals(2, p.denyIndex)
        assertEquals(listOf("down", "down", "enter"), p.keysFor(2))
        assertNull(p.hint)
        assertTrue(p.details.contains("Tool approval request"), p.details.toString())
        assertTrue("npm run db:migrate" in p.details.joinToString("\n"), p.details.toString())
        // With a provider's prompt, Always Allow is left out.
        val three = assertNotNull(
            BlockedPrompt.parse(
                "◆  Do you allow this tool call?\n│  ● Allow (Allow the tool call once)\n│  ○ Deny\n│  ○ Cancel\n└\n",
            ),
        )
        assertEquals(listOf("Allow", "Deny", "Cancel"), three.options.map { it.label })
    }

    @Test
    fun gooseElicitationChooseUsesPipeBars() {
        val p = assertNotNull(BlockedPrompt.parse("Requested by: developer\n| Choose a database to use\n|   Postgres\n| › SQLite\n|   MySQL\n"))
        assertEquals("Choose a database to use", p.question)
        assertEquals(listOf("Requested by: developer"), p.details)
        assertEquals(listOf("Postgres", "SQLite", "MySQL"), p.options.map { it.label })
        assertEquals(1, p.selected)
        assertEquals(listOf("up", "enter"), p.keysFor(0))
    }
}

class GooseFollowTest {
    private val schema = """
        CREATE TABLE sessions (
          id TEXT PRIMARY KEY, name TEXT, user_set_name INTEGER DEFAULT 0, session_type TEXT DEFAULT 'user',
          working_dir TEXT NOT NULL, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
          archived_at TIMESTAMP, parent_session_id TEXT
        );
        CREATE TABLE messages (
          id INTEGER PRIMARY KEY AUTOINCREMENT, message_id TEXT, session_id TEXT NOT NULL, role TEXT NOT NULL,
          content_json TEXT NOT NULL, created_timestamp INTEGER NOT NULL, metadata_json TEXT
        );
    """.trimIndent()

    private fun sqliteAvailable(): Boolean = runCatching {
        val p = ProcessBuilder("sqlite3", "-version").start()
        p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0
    }.getOrDefault(false)

    private fun sql(db: File, query: String) {
        val p = ProcessBuilder("sqlite3", db.path).redirectErrorStream(true).start()
        p.outputStream.use { it.write(query.toByteArray()) }
        val out = p.inputStream.bufferedReader().readText()
        assertTrue(p.waitFor(10, TimeUnit.SECONDS), "sqlite3 timed out")
        assertEquals(0, p.exitValue(), out)
    }

    private fun message(session: String, role: String, content: String, metadata: String = """{"userVisible":true}""", at: Long = 1) =
        """INSERT INTO messages (session_id, role, content_json, created_timestamp, metadata_json) VALUES ('$session', '$role', '$content', $at, '$metadata');"""

    /** Sets up a database under a temporary root and returns it (GOOSE_PATH_ROOT). */
    private fun setup(sessions: String, messages: String = ""): File {
        val root = kotlin.io.path.createTempDirectory("goose").toFile()
        val dir = File(root, "data/sessions").apply { mkdirs() }
        val db = File(dir, "sessions.db")
        sql(db, schema + "\n" + sessions + "\n" + messages)
        return root
    }

    private fun command(ref: AgentSessionRef, root: File): ProcessBuilder =
        ProcessBuilder("sh", "-c", TranscriptFollower.command(ref)).apply {
            environment()["GOOSE_PATH_ROOT"] = root.absolutePath
            environment().remove("XDG_DATA_HOME")
        }

    private fun readLines(p: Process, n: Int): List<String> {
        val reader = p.inputStream.bufferedReader()
        return List(n) { reader.readLine() }
    }

    @Test
    fun streamsRowsAndFollowsNewOnes() {
        if (!sqliteAvailable()) return
        val root = setup(
            "INSERT INTO sessions (id, name, working_dir, updated_at) VALUES ('s1', 'fix-login', '/repo/app', '2026-10-17 07:00:00');",
            "INSERT INTO messages (session_id, role, content_json, created_timestamp, metadata_json) VALUES ('s1', 'user', '[{\"type\":\"text\",\"text\":\"hello\"}]', 1, '{\"userVisible\":true}');\n" +
                "INSERT INTO messages (session_id, role, content_json, created_timestamp, metadata_json) VALUES ('s1', 'assistant', '[{\"type\":\"text\",\"text\":\"hi\"}]', 2, '{\"userVisible\":true}');",
        )
        try {
            val db = File(root, "data/sessions/sessions.db")
            val p = command(AgentSessionRef("goose", "id", "s1"), root).start()
            val reader = p.inputStream.bufferedReader()
            assertEquals("@@rows 0 ${db.path}", reader.readLine())
            val first = reader.readLine()
            assertTrue(first.contains("\"role\":\"user\"") && first.contains("hello"), first)
            val second = reader.readLine()
            assertTrue(second.contains("\"role\":\"assistant\"") && second.contains("hi"), second)
            sql(db, message("s1", "user", """[{"type":"text","text":"next"}]""", at = 3))
            val third = reader.readLine()
            assertTrue(third.contains("next"), third)
            p.outputStream.close()
            assertTrue(p.waitFor(5, TimeUnit.SECONDS), "goose follower kept running after input closed")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun findsByFolderNameOrLatestAndEndsWhenTheSessionChanges() {
        if (!sqliteAvailable()) return
        val root = setup(
            """
            INSERT INTO sessions (id, name, working_dir, updated_at) VALUES ('old', 'work', '/repo/app', '2026-10-17 07:00:00');
            INSERT INTO sessions (id, name, working_dir, updated_at) VALUES ('new', 'other', '/repo/app', '2026-10-17 07:05:00');
            """.trimIndent(),
            message("new", "user", """[{"type":"text","text":"from newest"}]""") + "\n" +
                message("old", "user", """[{"type":"text","text":"from old"}]"""),
        )
        try {
            val db = File(root, "data/sessions/sessions.db")
            // The folder picks the newest session there.
            command(AgentSessionRef("goose", "cwd", "/repo/app/"), root).start().let { p ->
                val r = p.inputStream.bufferedReader()
                assertTrue(r.readLine().startsWith("@@rows "))
                assertTrue(r.readLine().contains("from newest"))
                // A newer session in the folder ends this stream, so the app follows that one.
                sql(db, "INSERT INTO sessions (id, name, working_dir, updated_at) VALUES ('newer', 'x', '/repo/app', '2026-10-17 07:10:00');")
                p.outputStream.close()
                assertTrue(p.waitFor(5, TimeUnit.SECONDS))
            }
            // By name (or id).
            command(AgentSessionRef("goose", "name", "work"), root).start().let { p ->
                val r = p.inputStream.bufferedReader()
                assertTrue(r.readLine().startsWith("@@rows "))
                assertTrue(r.readLine().contains("from old"))
                p.outputStream.close()
                assertTrue(p.waitFor(5, TimeUnit.SECONDS))
            }
            assertTrue(command(AgentSessionRef("goose", "latest", "."), root).start().let { p ->
                val r = p.inputStream.bufferedReader()
                val header = r.readLine()
                p.destroy()
                header.startsWith("@@rows ")
            })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun missingDatabaseOrSessionSaysMissing() {
        if (!sqliteAvailable()) return
        val empty = kotlin.io.path.createTempDirectory("goose-none").toFile()
        try {
            command(AgentSessionRef("goose", "cwd", "/repo/app"), empty).start().let { p ->
                assertEquals("@@missing", p.inputStream.bufferedReader().readLine())
                assertTrue(p.waitFor(5, TimeUnit.SECONDS))
            }
        } finally {
            empty.deleteRecursively()
        }
        val root = setup("INSERT INTO sessions (id, name, working_dir) VALUES ('s1', 'a', '/repo/app');")
        try {
            command(AgentSessionRef("goose", "id", "nope"), root).start().let { p ->
                assertEquals("@@missing", p.inputStream.bufferedReader().readLine())
                assertTrue(p.waitFor(5, TimeUnit.SECONDS))
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
