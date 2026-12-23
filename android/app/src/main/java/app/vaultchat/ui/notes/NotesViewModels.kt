package app.vaultchat.ui.notes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.vaultchat.data.network.ApiResult
import app.vaultchat.data.notes.NoteDto
import app.vaultchat.data.notes.NoteLineDto
import app.vaultchat.data.notes.NotesApi
import app.vaultchat.data.notes.NotesRepository
import app.vaultchat.data.notes.SendResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.filterIsInstance
import app.vaultchat.domain.realtime.RealtimeSignals
import app.vaultchat.domain.realtime.RealtimeSignal
import kotlinx.coroutines.launch
import java.util.UUID

data class NotesState(
    val loading: Boolean = true,
    val notes: List<NoteDto> = emptyList(),
    /** Ids of the user's notes with text the server does not have yet. */
    val waiting: Set<String> = emptySet(),
    val offline: Boolean = false,
    /** A pull-to-refresh is running. */
    val refreshing: Boolean = false,
    /** The session ended (401): back to the sign-in screen. */
    val signedOut: Boolean = false,
)

/** The list of the user's own notes, the screen the app opens on (D-31, owner 2026-11-23). */
class NotesViewModel(private val repo: NotesRepository, signals: RealtimeSignals? = null) : ViewModel() {
    private val _state = MutableStateFlow(NotesState())
    val state: StateFlow<NotesState> = _state.asStateFlow()

    init {
        // The phone's copy shows at once, also without a network.
        viewModelScope.launch {
            repo.state.collect { on -> _state.update { it.copy(notes = on.notes, waiting = on.waiting, loading = it.loading && on.notes.isEmpty()) } }
        }
        // Live notes (owner 2026-11-26): a note or a line added by anyone shows at once, without pulling to refresh.
        signals?.let { live ->
            viewModelScope.launch { live.signals.filterIsInstance<RealtimeSignal.NotesChanged>().collect { repo.refreshOne(it.noteId) } }
            // The network is back: the list is read again and the "No connection" line goes.
            viewModelScope.launch { live.connected.collect { if (it && _state.value.offline) refresh() } }
        }
    }

    /** Reads the notes again; [pulled] shows the pull-to-refresh spinner meanwhile. */
    fun refresh(pulled: Boolean = false) {
        if (pulled) _state.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            val r = repo.refresh()
            _state.update {
                if (r is ApiResult.HttpError && r.status == 401) it.copy(signedOut = true)
                else it.copy(loading = false, refreshing = false, offline = r !is ApiResult.Ok)
            }
        }
    }
}

enum class SaveState {
    IDLE,
    SAVING,
    SAVED,
    /** Safe on the phone; sent when the server can be reached. */
    KEPT,
    FAILED,
}

data class EditorState(
    val loading: Boolean,
    val title: String = "",
    val body: String = "",
    val save: SaveState = SaveState.IDLE,
    val exists: Boolean = false,
    val deleted: Boolean = false,
    val signedOut: Boolean = false,
    /** False for a connected person's note: it is read only, but lines can be added. */
    val mine: Boolean = true,
    val authorUsername: String = "",
    val authorAvatar: String? = null,
    val lines: List<NoteLineDto> = emptyList(),
    /** When the note last changed (ISO time), shown under the title. */
    val updatedAt: String? = null,
    val sendingLine: Boolean = false,
    /** Adding or removing a line failed. */
    val lineFailed: Boolean = false,
)

/**
 * One note being read or written. Text is kept on the phone a moment after typing stops and sent shortly after that; leaving
 * does both at once. A new note is kept only once it has some text.
 */
class NoteEditorViewModel(
    private val repo: NotesRepository,
    noteId: String?,
    /** Outlives this screen, so the last save still finishes after Back. */
    private val outlive: CoroutineScope,
    /** A new note that starts as a checklist (owner 2026-11-25). */
    checklist: Boolean = false,
    signals: RealtimeSignals? = null,
) : ViewModel() {
    /** The phone chooses the id, so a note can be written, closed and opened again before the server knows it. */
    private val id: String = noteId ?: UUID.randomUUID().toString()
    private val _state = MutableStateFlow(
        EditorState(loading = noteId != null, exists = noteId != null, body = if (noteId == null && checklist) Checklist.OPEN else ""),
    )
    val state: StateFlow<EditorState> = _state.asStateFlow()
    private var pending: Job? = null

    /** Typed here and not yet kept on the phone. */
    private var dirty = false

    /** The note was there once: when it goes away, it was deleted. */
    private var seen = false

    init {
        viewModelScope.launch {
            if (noteId != null && repo.find(id) == null) repo.refreshOne(id)
            if (noteId != null && repo.find(id) == null) {
                // Neither on the phone nor on the server, or not to be reached: nothing here to write on.
                _state.update { it.copy(loading = false, mine = false, exists = false, save = SaveState.FAILED) }
            }
            // Lines added by others, and changes made elsewhere, show while the note is open.
            repo.state.collect { show(it.notes.firstOrNull { n -> n.id == id }, waiting = id in it.waiting) }
        }
        // The network is back: what was kept goes out, and the note says so.
        signals?.let { live -> viewModelScope.launch { live.connected.collect { if (it && _state.value.save == SaveState.KEPT) send() } } }
    }

    /** The user's own unsaved typing is never replaced. */
    private fun show(note: NoteDto?, waiting: Boolean) {
        if (note == null) {
            if (seen && !dirty) _state.update { it.copy(deleted = true) }
            return
        }
        seen = true
        val replaceText = !note.mine || !dirty
        _state.update {
            it.copy(
                loading = false,
                title = if (replaceText) note.title else it.title,
                body = if (replaceText) note.body else it.body,
                mine = note.mine,
                authorUsername = note.authorName,
                authorAvatar = note.authorAvatar,
                lines = note.lines,
                updatedAt = note.updatedAt,
                exists = repo.draft(id)?.isNew != true,
                save = if (it.save == SaveState.IDLE && waiting) SaveState.KEPT else it.save,
            )
        }
    }

    fun setTitle(value: String) = edit { it.copy(title = value.take(NotesApi.TITLE_MAX)) }

    fun setBody(value: String) = edit { it.copy(body = value.take(NotesApi.BODY_MAX)) }

    /** Saves the checklist's items (ticks and text) as the note's text. */
    fun setItems(items: List<CheckItem>) = setBody(Checklist.format(items))

    /** Switches the note between ordinary text and a checklist, keeping every line. */
    fun toggleChecklist() {
        val body = _state.value.body
        setBody(if (Checklist.isChecklist(body)) Checklist.toText(Checklist.parse(body)) else Checklist.format(Checklist.fromText(body)))
    }

    private fun edit(change: (EditorState) -> EditorState) {
        if (_state.value.loading || !_state.value.mine) return
        _state.update(change)
        dirty = true
        pending?.cancel()
        pending = viewModelScope.launch {
            delay(KEEP_AFTER_MS)
            keep()
            delay(SEND_AFTER_MS)
            send()
        }
    }

    /** Puts the text on the phone. */
    private fun keep() {
        if (!dirty) return
        val s = _state.value
        dirty = false
        // An empty checklist counts as empty.
        repo.keep(id, s.title, s.body, empty = s.title.isBlank() && (s.body.isBlank() || Checklist.isEmpty(s.body)))
    }

    /** Keeps and sends what is not saved yet; called on leaving the note. */
    fun leave() {
        pending?.cancel()
        keep()
        if (repo.draft(id) != null) outlive.launch { repo.send(id) }
    }

    /** The screen went away some other way (the app was closed, a call came in): the text stays on the phone. */
    override fun onCleared() = keep()

    private suspend fun send() {
        if (repo.draft(id) == null) return
        _state.update { it.copy(save = SaveState.SAVING) }
        val r = repo.send(id)
        _state.update {
            when (r) {
                SendResult.SENT -> it.copy(save = SaveState.SAVED, exists = true)
                SendResult.KEPT -> it.copy(save = SaveState.KEPT)
                SendResult.REFUSED -> it.copy(save = SaveState.FAILED)
                SendResult.SIGNED_OUT -> it.copy(signedOut = true)
            }
        }
    }

    /** Adds [text] as a line under the note; true once the server has it. */
    fun addLine(text: String, done: (Boolean) -> Unit) {
        val body = text.trim().take(NotesApi.LINE_MAX)
        if (body.isEmpty() || _state.value.sendingLine) return
        _state.update { it.copy(sendingLine = true, lineFailed = false) }
        viewModelScope.launch {
            val r = repo.addLine(id, body)
            _state.update {
                when {
                    r is ApiResult.Ok -> it.copy(sendingLine = false)
                    r is ApiResult.HttpError && r.status == 401 -> it.copy(signedOut = true)
                    r is ApiResult.HttpError && r.status == 404 -> it.copy(deleted = true)
                    else -> it.copy(sendingLine = false, lineFailed = true)
                }
            }
            done(r is ApiResult.Ok)
        }
    }

    /** Removes a line the user added, or any line under their own note. */
    fun deleteLine(lineId: String) {
        viewModelScope.launch {
            val r = repo.deleteLine(id, lineId)
            _state.update {
                when {
                    r is ApiResult.Ok -> it.copy(lineFailed = false)
                    r is ApiResult.HttpError && r.status == 401 -> it.copy(signedOut = true)
                    else -> it.copy(lineFailed = true)
                }
            }
        }
    }

    fun delete() {
        if (!_state.value.mine) return
        pending?.cancel()
        keep()
        viewModelScope.launch {
            val r = repo.delete(id)
            _state.update {
                when {
                    r is ApiResult.Ok -> it.copy(deleted = true)
                    r is ApiResult.HttpError && r.status == 401 -> it.copy(signedOut = true)
                    else -> it.copy(save = SaveState.FAILED)
                }
            }
        }
    }

    private companion object {
        const val KEEP_AFTER_MS = 250L
        const val SEND_AFTER_MS = 550L
    }
}
