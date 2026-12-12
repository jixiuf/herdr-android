package com.makefunstuff.herdr.core

import com.makefunstuff.herdr.core.chat.ChatItem
import com.makefunstuff.herdr.core.chat.FxSessions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** fx's CLI answers, as `fx sessions --live --json` and `fx session <id> --json` printed them (paths scrubbed). */
class FxSessionsTest {
    private val live = """
        {"kind":"live_sessions","count":1,"sessions":[
          {"id":"WW_3BCVrqX5w","title":"android says herdr","workspace_root":"/work/repo",
           "saved_model":"deepseek-flash","state":"working","pid":3469,
           "created_at_ms":1797042999184,"updated_at_ms":1797058568869,
           "agents":[{"name":"claude","address":"WW_3BCVrqX5w/claude","id":"tuMNF1wWkMjn","state":"idle",
                      "agents":[{"name":"claude","address":"WW_3BCVrqX5w/claude/claude","id":"zyFRTBGI75nF","state":"working","agents":[]}]}]}]}
    """.trimIndent()

    private val detail = """
        {"kind":"session_detail","id":"WW_3BCVrqX5w","created_at_ms":1,"updated_at_ms":2,
         "history_len":3,"first_turn":1,"conversation_language":"und-Latn","history":[
          {"kind":"assistant","user":{"text":"run the tests","images":[]},"assistant":"All green.",
           "completed_tool_names":[],
           "tool_call":{"id":"call_1","name":"shell","arguments_json":"{\"action\":\"run\",\"command\":\"just test\"}"},
           "execution":{"schema_version":3,"tool_steps":[
             {"assistant":"","tool_calls":[{"id":"call_1","name":"shell","arguments_json":"{\"action\":\"run\",\"command\":\"just test\"}"}]}],
           "files":[{"path":"/w/a.kt","action":"write"},{"path":"/w/b.kt","action":"read"}]}},
          {"kind":"interrupted","user":{"text":"stop","images":[{"kind":"png"}]},"assistant":null},
          {"kind":"assistant","user":{"text":"and the build?","images":[]},"assistant":"Also fine."}
        ]}
    """.trimIndent()

    @Test
    fun readsTheSessionAPidRuns() {
        val sessions = FxSessions.parseLive(live)
        assertEquals(1, sessions.size)
        assertEquals("WW_3BCVrqX5w", sessions[0].id)
        assertEquals(3469L, sessions[0].pid)
        assertEquals("working", sessions[0].state)
        assertEquals("deepseek-flash", sessions[0].model)
    }

    @Test
    fun readsTheHelpersItNests() {
        val agent = FxSessions.parseLive(live)[0].agents.single()
        assertEquals("claude", agent.name)
        assertEquals("WW_3BCVrqX5w/claude", agent.address)
        assertEquals("idle", agent.state)
        assertEquals("WW_3BCVrqX5w/claude/claude", agent.agents.single().address)
        assertEquals("working", agent.agents.single().state)
    }

    @Test
    fun readsTurnsAndTheirTools() {
        val turns = FxSessions.parseDetail(detail)
        assertEquals(3, turns.size)
        assertEquals("run the tests", turns[0].user)
        assertEquals("All green.", turns[0].assistant)
        assertEquals(1, turns[0].tools.size)
        assertEquals("shell", turns[0].tools[0].name)
        assertTrue(turns[0].tools[0].arguments!!.contains("just test"))
        assertTrue(turns[1].interrupted)
        assertNull(turns[1].assistant)
        assertEquals(1, turns[1].images)
        assertEquals(listOf("/w/a.kt", "/w/b.kt"), turns[0].files)
    }

    @Test
    fun makesChatItems() {
        val items = FxSessions.items(FxSessions.parseDetail(detail))
        val kinds = items.map { it::class.simpleName }
        assertEquals(listOf("User", "Tool", "Notice", "Agent", "User", "Notice", "User", "Agent"), kinds)
        val tool = items.filterIsInstance<ChatItem.Tool>().single()
        assertEquals("shell", tool.name)
        assertEquals("just test", tool.summary)
        assertEquals("fx-0-tool-0", tool.id)
        assertEquals("2 files: a.kt, b.kt", (items[2] as ChatItem.Notice).text)
        assertEquals("interrupted", (items[5] as ChatItem.Notice).text)
    }

    @Test
    fun readsTheTurnInProgressFromTheLog() {
        val log = """
            {"kind":"item","turn":1,"type":"assistant_running","data":{"text":"Looking at it.","provider_replay":null}}
            {"kind":"item","turn":1,"type":"assistant","data":{"text":"Looking at it."}}
            {"kind":"item","turn":2,"type":"tool_running","data":{"call_id":"c1","tool_name":"shell","arguments_json":"{\"action\":\"run\",\"command\":\"git status\"}"}}
            {"kind":"turn_started","turn":2}
        """.trimIndent()
        val running = FxSessions.parseRunning(log)
        assertEquals("shell", running?.tool)
        assertTrue(running?.arguments!!.contains("git status"))
        val items = FxSessions.runningItems(running)
        assertEquals(listOf("Tool"), items.map { it::class.simpleName })
        val tool = items[0] as ChatItem.Tool
        assertEquals("git status", tool.summary)
        assertEquals(com.makefunstuff.herdr.core.chat.ToolState.Running, tool.state)
    }

    @Test
    fun readsTheAnswerBeingWritten() {
        val log = """
            {"kind":"item","turn":1,"type":"assistant","data":{"text":"First."}}
            {"kind":"item","turn":2,"type":"assistant_running","data":{"text":"Half a sen"}}
        """.trimIndent()
        val running = FxSessions.parseRunning(log)
        assertEquals("Half a sen", running?.text)
        assertEquals("", running?.tool)
    }

    @Test
    fun aToolWithItsResultIsNotRunning() {
        val log = """
            {"kind":"item","turn":2,"type":"tool_running","data":{"call_id":"c1","tool_name":"shell","arguments_json":"{}"}}
            {"kind":"item","turn":2,"type":"tool_result","data":{"call_id":"c1","status":"ok"}}
        """.trimIndent()
        assertNull(FxSessions.parseRunning(log))
    }

    @Test
    fun theEndOfATurnIsNotRunning() {
        val log = """
            {"kind":"item","turn":1,"type":"assistant_running","data":{"text":"Done."}}
            {"kind":"item","turn":1,"type":"assistant","data":{"text":"Done."}}
        """.trimIndent()
        assertNull(FxSessions.parseRunning(log))
        assertTrue(FxSessions.runningItems(null).isEmpty())
    }

    @Test
    fun ignoresWhatIsNotFxsAnswer() {
        assertTrue(FxSessions.parseLive("fx: command not found").isEmpty())
        assertTrue(FxSessions.parseDetail("").isEmpty())
        assertTrue(FxSessions.parseLive("""{"kind":"live_sessions","count":0,"sessions":[]}""").isEmpty())
    }

    @Test
    fun runsInTheAgentsFolder() {
        val live = FxSessions.liveCommand("/work/my repo")
        assertTrue(live.startsWith("sh -c "), "fx runs where the login shell's PATH is")
        assertTrue(live.contains("fx sessions --live --json"))
        assertTrue(live.contains("/work/my repo"))
        val detail = FxSessions.detailCommand("/work", "WW_3BCVrqX5w")
        assertTrue(detail.startsWith("sh -c "))
        assertTrue(detail.contains("fx session"))
        assertTrue(detail.contains("/work"))
        assertTrue(detail.contains("WW_3BCVrqX5w"))
        assertTrue(detail.contains("--json --tail 200"))
    }
}
