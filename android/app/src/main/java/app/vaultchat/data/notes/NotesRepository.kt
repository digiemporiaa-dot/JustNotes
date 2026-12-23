package app.vaultchat.data.notes

import app.vaultchat.data.Kept
import app.vaultchat.data.network.ApiResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.time.Instant
import java.util.UUID

/** What the server does with notes ([NotesApi]; a fake in tests). */
interface NotesRemote {
    suspend fun list(): ApiResult<NotesDto>
    suspend fun get(id: String): ApiResult<NoteDto>
    suspend fun create(id: String, title: String, body: String): ApiResult<NoteDto>
    suspend fun update(id: String, title: String, body: String): ApiResult<NoteDto>
    suspend fun delete(id: String): ApiResult<Unit>
    suspend fun addLine(id: String, body: String): ApiResult<NoteDto>
    suspend fun deleteLine(id: String, lineId: String): ApiResult<Unit>
}

/** A note's text as written on this phone and not yet known to the server. */
@Serializable
data class NoteDraft(
    val id: String,
    val title: String,
    val body: String,
    /** The server has never confirmed this note. */
    val isNew: Boolean,
    /** A new note that was sent at least once: the server may have it although the answer never came. */
    val tried: Boolean = false,
    /** The server's text this one was written on top of. */
    val baseTitle: String = "",
    val baseBody: String = "",
    val changedAt: String,
)

/** Unsent text by user id: it outlives a sign-out, and nobody else who signs in on this phone sees it. */
@Serializable
data class SavedDrafts(val byUser: Map<String, List<NoteDraft>> = emptyMap())

/** The user's own notes as last read, so they can be read and changed without a network. */
@Serializable
data class SavedNotes(val userId: String, val notes: List<NoteDto>)

data class NotesOnPhone(
    /** Everything the user can see, with their unsent text already in place, newest change first. */
    val notes: List<NoteDto> = emptyList(),
    /** Ids of notes with text the server does not have yet. */
    val waiting: Set<String> = emptySet(),
)

enum class SendResult {
    /** The server has the text (or there was nothing to send). */
    SENT,
    /** The server could not be reached: the text stays on the phone and goes out later. */
    KEPT,
    /** The server refused it; the text stays on the phone. */
    REFUSED,
    SIGNED_OUT,
}

/**
 * The notes (D-31), the phone's copy first (owner 2026-12-23): what the user writes is kept on the phone at once and sent as
 * soon as the server can be reached, so nothing is lost without a network or when the app is closed. Connected people's
 * notes are held in memory only.
 */
class NotesRepository(
    private val remote: NotesRemote,
    private val savedNotes: Kept<SavedNotes>,
    private val savedDrafts: Kept<SavedDrafts>,
    private val scope: CoroutineScope,
    /** Writes to the phone's storage one after the other. */
    private val disk: CoroutineDispatcher,
    private val userId: () -> String?,
    private val now: () -> Instant = Instant::now,
) {
    private val lock = Any()
    private val sending = Mutex()

    private var notesOf: String? = null
    private var notes: List<NoteDto> = emptyList()
    private var drafts: SavedDrafts = savedDrafts.load() ?: SavedDrafts()

    /** Counts what was sent, so a list read meanwhile is known to be old. */
    private var sent = 0

    private val _state = MutableStateFlow(NotesOnPhone())
    val state: StateFlow<NotesOnPhone> = _state.asStateFlow()

    init {
        savedNotes.load()?.let {
            notesOf = it.userId
            notes = it.notes
        }
        publish()
    }

    private fun own(): List<NoteDraft> = userId()?.let { drafts.byUser[it] }.orEmpty()

    fun draft(id: String): NoteDraft? = synchronized(lock) { own().firstOrNull { it.id == id } }

    fun find(id: String): NoteDto? = state.value.notes.firstOrNull { it.id == id }

    /** Shows what is there now. */
    private fun publish() = synchronized(lock) {
        val known = if (notesOf != null && notesOf == userId()) notes else emptyList()
        val unsent = own()
        val first = unsent.sortedByDescending { it.changedAt }.map { d ->
            known.firstOrNull { it.id == d.id }?.copy(title = d.title, body = d.body, updatedAt = d.changedAt)
                ?: NoteDto(id = d.id, title = d.title, body = d.body, createdAt = d.changedAt, updatedAt = d.changedAt)
        }
        val waiting = unsent.map { it.id }.toSet()
        _state.value = NotesOnPhone(first + known.filterNot { it.id in waiting }, waiting)
    }

    private fun changeNotes(change: (List<NoteDto>) -> List<NoteDto>) {
        val id = userId() ?: return
        synchronized(lock) {
            notes = change(if (notesOf == id) notes else emptyList())
            notesOf = id
            val copy = SavedNotes(id, notes.filter { it.mine }.take(KEEP_NOTES))
            publish()
            scope.launch(disk) { savedNotes.save(copy) }
        }
    }

    private fun changeDrafts(change: (List<NoteDraft>) -> List<NoteDraft>) {
        val id = userId() ?: return
        synchronized(lock) {
            val next = change(own())
            val copy = SavedDrafts(if (next.isEmpty()) drafts.byUser - id else drafts.byUser + (id to next))
            drafts = copy
            publish()
            scope.launch(disk) { savedDrafts.save(copy) }
        }
    }

    private fun put(draft: NoteDraft) = changeDrafts { all -> all.filterNot { it.id == draft.id } + draft }

    private fun drop(id: String) = changeDrafts { all -> all.filterNot { it.id == id } }

    /** Keeps the user's text of note [id] on the phone. A new note without any text is not kept. */
    fun keep(id: String, title: String, body: String, empty: Boolean) {
        val before = draft(id)
        val server = synchronized(lock) { notes.firstOrNull { it.id == id && notesOf == userId() } }
        val isNew = before?.isNew ?: (server == null)
        if (isNew && empty && before?.tried != true) {
            if (before != null) drop(id)
            return
        }
        put(
            (before ?: NoteDraft(id, "", "", isNew, baseTitle = server?.title.orEmpty(), baseBody = server?.body.orEmpty(), changedAt = ""))
                .copy(title = title, body = body, changedAt = now().toString()),
        )
    }

    /** Sends the kept text of note [id]. */
    suspend fun send(id: String): SendResult = sending.withLock { sendLocked(id) }

    private suspend fun sendLocked(id: String): SendResult {
        val d = draft(id) ?: return SendResult.SENT
        if (d.isNew && !d.tried) changeDrafts { all -> all.map { if (it.id == id) it.copy(tried = true) else it } }
        var r = if (d.isNew) remote.create(id, d.title, d.body) else remote.update(id, d.title, d.body)
        // Deleted on another phone while this text was waiting: the text is worth more than the deletion.
        if (!d.isNew && r is ApiResult.HttpError && r.status == 404) r = remote.create(id, d.title, d.body)
        return when (r) {
            is ApiResult.Ok -> {
                sent++
                val note = r.value
                changeNotes { all -> listOf(note) + all.filterNot { it.id == id } }
                // Text typed while this was on its way stays, on top of what the server has now.
                changeDrafts { all ->
                    all.mapNotNull {
                        when {
                            it.id != id -> it
                            it.title == d.title && it.body == d.body -> null
                            else -> it.copy(isNew = false, tried = false, baseTitle = d.title, baseBody = d.body)
                        }
                    }
                }
                SendResult.SENT
            }
            is ApiResult.HttpError -> when {
                r.status == 401 -> SendResult.SIGNED_OUT
                r.status == 429 || r.status >= 500 -> SendResult.KEPT
                else -> SendResult.REFUSED
            }
            ApiResult.NetworkError -> SendResult.KEPT
        }
    }

    /** Reads all notes, then sends what waited on the phone. */
    suspend fun refresh(): ApiResult<Unit> {
        val id = userId()
        var before = sent
        var r = remote.list()
        if (r is ApiResult.Ok && sent != before) {
            before = sent
            r = remote.list()
        }
        if (r !is ApiResult.Ok) return if (r is ApiResult.HttpError) r else ApiResult.NetworkError
        // Signed out, or someone else signed in, while it was read.
        if (id == null || id != userId()) return ApiResult.Ok(Unit)
        val items = r.value.items
        if (sent == before) changeNotes { items }
        sending.withLock {
            for (d in synchronized(lock) { own() }) {
                val server = items.firstOrNull { it.id == d.id }
                val changedElsewhere = !d.isNew && server != null && (server.title != d.baseTitle || server.body != d.baseBody) &&
                    (server.title != d.title || server.body != d.body)
                if (changedElsewhere) {
                    // Both texts are kept: this phone's becomes a note of its own.
                    val copy = d.copy(id = UUID.randomUUID().toString(), isNew = true, tried = false, baseTitle = "", baseBody = "")
                    changeDrafts { all -> all.map { if (it.id == d.id) copy else it } }
                    sendLocked(copy.id)
                } else {
                    sendLocked(d.id)
                }
            }
        }
        return ApiResult.Ok(Unit)
    }

    /** The server can be reached again: sends what waited, if anything did. */
    suspend fun flush() {
        if (synchronized(lock) { own() }.isNotEmpty()) refresh()
    }

    /** Note [id] changed on the server: reads only that one. */
    suspend fun refreshOne(id: String) {
        when (val r = remote.get(id)) {
            is ApiResult.Ok -> changeNotes { all -> listOf(r.value) + all.filterNot { it.id == id } }
            // Deleted (or a server that cannot read one note yet): the whole list tells.
            is ApiResult.HttpError -> if (r.status == 404) refresh()
            ApiResult.NetworkError -> Unit
        }
    }

    suspend fun delete(id: String): ApiResult<Unit> = sending.withLock {
        val d = draft(id)
        val onlyHere = find(id) == null || (d != null && d.isNew && !d.tried)
        val r = if (onlyHere) ApiResult.Ok(Unit) else remote.delete(id)
        if (r is ApiResult.Ok || (r is ApiResult.HttpError && r.status == 404)) {
            sent++
            drop(id)
            changeNotes { all -> all.filterNot { it.id == id } }
            ApiResult.Ok(Unit)
        } else {
            r
        }
    }

    suspend fun addLine(id: String, body: String): ApiResult<NoteDto> {
        val r = remote.addLine(id, body)
        if (r is ApiResult.Ok) {
            sent++
            changeNotes { all -> listOf(r.value) + all.filterNot { it.id == id } }
        }
        return r
    }

    suspend fun deleteLine(id: String, lineId: String): ApiResult<Unit> {
        val r = remote.deleteLine(id, lineId)
        if (r is ApiResult.Ok || (r is ApiResult.HttpError && r.status == 404)) {
            sent++
            changeNotes { all -> all.map { n -> if (n.id == id) n.copy(lines = n.lines.filterNot { it.id == lineId }) else n } }
            return ApiResult.Ok(Unit)
        }
        return r
    }

    /** Signed out: the notes leave the phone. Text the server does not have yet stays for this user's next sign-in. */
    fun clear() {
        synchronized(lock) {
            notesOf = null
            notes = emptyList()
            publish()
            scope.launch(disk) { savedNotes.save(null) }
        }
    }

    private companion object {
        /** Own notes kept on the phone, newest first. */
        const val KEEP_NOTES = 300
    }
}
