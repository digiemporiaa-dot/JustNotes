package app.vaultchat.data

import app.vaultchat.data.network.ApiResult
import app.vaultchat.data.notes.NoteDto
import app.vaultchat.data.notes.NotesDto
import app.vaultchat.data.notes.NotesRemote
import app.vaultchat.data.notes.NotesRepository
import app.vaultchat.data.notes.SavedDrafts
import app.vaultchat.data.notes.SavedNotes
import app.vaultchat.data.notes.SendResult
import app.vaultchat.domain.realtime.RealtimeSignal
import app.vaultchat.domain.realtime.RealtimeSignals
import app.vaultchat.ui.notes.NoteEditorViewModel
import app.vaultchat.ui.notes.SaveState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant

/** Notes are kept on the phone first (owner 2026-12-23): nothing written without a network is lost. */
@OptIn(ExperimentalCoroutinesApi::class)
class NotesRepositoryTest {
    @get:Rule val folder = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    private class Server : NotesRemote {
        val notes = linkedMapOf<String, NoteDto>()
        var reachable = true
        /** The next request arrives, but its answer gets lost. */
        var loseAnswer = false
        var requests = 0
        private var clock = 0
        private fun <T> answer(run: () -> ApiResult<T>): ApiResult<T> {
            requests++
            if (!reachable) return ApiResult.NetworkError
            val r = run()
            if (loseAnswer) {
                loseAnswer = false
                return ApiResult.NetworkError
            }
            return r
        }
        fun put(id: String, title: String, body: String, mine: Boolean = true): NoteDto {
            val at = Instant.parse("2026-12-23T10:00:00Z").plusSeconds((clock++).toLong()).toString()
            val lines = notes.remove(id)?.lines.orEmpty()
            return NoteDto(id, title, body, at, at, mine = mine, authorUsername = if (mine) "alice" else "bob", lines = lines).also { notes[id] = it }
        }
        private fun <T> gone(): ApiResult<T> = ApiResult.HttpError(404, "NOT_FOUND", null)
        override suspend fun list() = answer { ApiResult.Ok(NotesDto(notes.values.reversed())) }
        override suspend fun get(id: String) = answer { notes[id]?.let { ApiResult.Ok(it) } ?: gone() }
        override suspend fun create(id: String, title: String, body: String) = answer { ApiResult.Ok(put(id, title, body)) }
        override suspend fun update(id: String, title: String, body: String) = answer { if (id in notes) ApiResult.Ok(put(id, title, body)) else gone() }
        override suspend fun delete(id: String) = answer { if (notes.remove(id) != null) ApiResult.Ok(Unit) else gone() }
        override suspend fun addLine(id: String, body: String) = answer { gone<NoteDto>() }
        override suspend fun deleteLine(id: String, lineId: String) = answer { gone<Unit>() }
    }

    private class Signals : RealtimeSignals {
        override val signals = MutableSharedFlow<RealtimeSignal>()
        override val connected = MutableStateFlow(false)
    }

    private val server = Server()
    private var user: String? = "u1"

    @Before fun main() = Dispatchers.setMain(dispatcher)

    @After fun reset() = Dispatchers.resetMain()

    /** Opens the app: a second call is the app started again on the same phone. */
    private fun TestScope.open() = NotesRepository(
        server,
        JsonFile(folder.root.resolve("notes.json"), SavedNotes.serializer()),
        JsonFile(folder.root.resolve("drafts.json"), SavedDrafts.serializer()),
        this,
        dispatcher,
        userId = { user },
    )

    private fun NotesRepository.texts() = state.value.notes.map { it.body }

    @Test
    fun `a note written without a network survives closing the app and is sent once`() = runTest(dispatcher) {
        server.reachable = false
        open().keep("n1", "", "written on the train", empty = false)
        advanceUntilIdle()

        val again = open()
        assertEquals(listOf("written on the train"), again.texts())
        assertEquals(setOf("n1"), again.state.value.waiting)
        assertEquals(ApiResult.NetworkError, again.refresh())
        assertEquals(listOf("written on the train"), again.texts())

        server.reachable = true
        again.flush()
        assertEquals("written on the train", server.notes["n1"]!!.body)
        assertEquals(emptySet<String>(), again.state.value.waiting)
        advanceUntilIdle()
        assertEquals(emptySet<String>(), open().state.value.waiting)
        val before = server.requests
        again.flush()
        assertEquals("nothing waits, nothing is asked", before, server.requests)
    }

    @Test
    fun `an answer that got lost does not make a second note`() = runTest(dispatcher) {
        val repo = open()
        repo.keep("n1", "Shopping", "milk", empty = false)
        server.loseAnswer = true
        assertEquals(SendResult.KEPT, repo.send("n1"))
        repo.keep("n1", "Shopping", "milk, eggs", empty = false)
        assertEquals(SendResult.SENT, repo.send("n1"))
        assertEquals(listOf("milk, eggs"), server.notes.values.map { it.body })
    }

    @Test
    fun `the user's own notes can be read and changed without a network, other people's are not kept`() = runTest(dispatcher) {
        server.put("mine", "", "old text")
        server.put("bobs", "", "from bob", mine = false)
        open().refresh()
        advanceUntilIdle()
        server.reachable = false
        val repo = open()
        assertEquals(listOf("old text"), repo.texts())
        repo.keep("mine", "", "new text", empty = false)
        assertEquals(SendResult.KEPT, repo.send("mine"))
        server.reachable = true
        repo.refresh()
        assertEquals("new text", server.notes["mine"]!!.body)
        assertEquals(listOf("new text", "from bob"), repo.texts())
    }

    @Test
    fun `when both sides changed, both texts are kept`() = runTest(dispatcher) {
        server.put("n1", "", "base")
        val repo = open()
        repo.refresh()
        server.reachable = false
        repo.keep("n1", "", "from this phone", empty = false)
        server.put("n1", "", "from the new phone")
        server.reachable = true
        repo.refresh()
        assertEquals(setOf("from the new phone", "from this phone"), server.notes.values.map { it.body }.toSet())
        assertEquals("from the new phone", server.notes["n1"]!!.body)
        assertEquals(2, repo.state.value.notes.size)
        assertEquals(emptySet<String>(), repo.state.value.waiting)
    }

    @Test
    fun `text for a note deleted elsewhere is not lost`() = runTest(dispatcher) {
        server.put("n1", "", "base")
        val repo = open()
        repo.refresh()
        repo.keep("n1", "", "a long story", empty = false)
        server.notes.clear()
        assertEquals(SendResult.SENT, repo.send("n1"))
        assertEquals(listOf("a long story"), server.notes.values.map { it.body })
    }

    @Test
    fun `an empty new note is not kept, and an unsent one can be deleted without a network`() = runTest(dispatcher) {
        server.reachable = false
        val repo = open()
        repo.keep("n1", "", "", empty = true)
        assertTrue(repo.texts().isEmpty())
        repo.keep("n1", "", "x", empty = false)
        repo.keep("n1", "", "", empty = true)
        assertTrue(repo.texts().isEmpty())
        repo.keep("n2", "", "y", empty = false)
        assertEquals(ApiResult.Ok(Unit), repo.delete("n2"))
        assertTrue(repo.texts().isEmpty())
        assertEquals(0, server.requests)
        // One the server knows cannot be deleted without it: it stays.
        server.reachable = true
        repo.keep("n3", "", "z", empty = false)
        repo.send("n3")
        server.reachable = false
        assertEquals(ApiResult.NetworkError, repo.delete("n3"))
        assertEquals(listOf("z"), repo.texts())
    }

    @Test
    fun `after signing out nobody else sees the notes, and unsent text waits for its writer`() = runTest(dispatcher) {
        server.put("n1", "", "sent")
        val repo = open()
        repo.refresh()
        server.reachable = false
        repo.keep("n2", "", "not sent", empty = false)
        advanceUntilIdle()
        user = null
        repo.clear()
        assertTrue(repo.texts().isEmpty())
        user = "u2"
        advanceUntilIdle()
        val other = open()
        assertTrue(other.texts().isEmpty())
        other.keep("n9", "", "someone else's", empty = false)
        advanceUntilIdle()
        user = "u1"
        assertEquals(listOf("not sent"), open().texts())
    }

    @Test
    fun `the editor keeps text on the phone at once and says so, then sends it when the network is back`() = runTest(dispatcher) {
        server.reachable = false
        val repo = open()
        val live = Signals()
        val editor = NoteEditorViewModel(repo, null, this, signals = live)
        runCurrent()
        editor.setBody("idea")
        advanceTimeBy(300)
        assertEquals("kept before anything is sent", listOf("idea"), repo.texts())
        assertEquals(0, server.requests)
        advanceTimeBy(1_000)
        assertEquals(SaveState.KEPT, editor.state.value.save)
        assertFalse(editor.state.value.exists)

        server.reachable = true
        live.connected.value = true
        runCurrent()
        assertEquals(SaveState.SAVED, editor.state.value.save)
        assertTrue(editor.state.value.exists)
        assertEquals(listOf("idea"), server.notes.values.map { it.body })

        // Leaving right after typing keeps and sends the last words too.
        editor.setBody("idea, longer")
        editor.leave()
        assertEquals(listOf("idea, longer"), repo.texts())
        runCurrent()
        assertEquals(listOf("idea, longer"), server.notes.values.map { it.body })
        coroutineContext[kotlinx.coroutines.Job]!!.children.forEach { it.cancel() }
    }

    @Test
    fun `an open note shows changes made elsewhere, but never over the user's own typing`() = runTest(dispatcher) {
        server.put("n1", "", "base")
        val repo = open()
        repo.refresh()
        val editor = NoteEditorViewModel(repo, "n1", this)
        runCurrent()
        assertEquals("base", editor.state.value.body)
        server.put("n1", "", "changed elsewhere")
        repo.refreshOne("n1")
        runCurrent()
        assertEquals("changed elsewhere", editor.state.value.body)
        editor.setBody("typing")
        server.put("n1", "", "changed again")
        repo.refreshOne("n1")
        runCurrent()
        assertEquals("typing", editor.state.value.body)
        advanceTimeBy(1_000)
        server.notes.clear()
        repo.refresh()
        runCurrent()
        assertTrue(editor.state.value.deleted)
    }

    @Test
    fun `a file that cannot be read counts as none`() {
        val file = folder.root.resolve("notes.json").apply { writeText("{ broken") }
        assertNull(JsonFile(file, SavedNotes.serializer()).load())
    }
}
