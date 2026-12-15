package app.vaultchat.ui.treat

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.BitmapFactory
import android.text.format.DateUtils
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.vaultchat.R
import app.vaultchat.domain.realtime.RealtimeSignal
import app.vaultchat.domain.realtime.RealtimeSignals
import app.vaultchat.domain.realtime.pollWithSignals
import app.vaultchat.domain.treat.Treat
import app.vaultchat.domain.treat.TreatCounts
import app.vaultchat.domain.treat.TreatKind
import app.vaultchat.domain.treat.TreatRepository
import app.vaultchat.domain.treat.TreatResult
import app.vaultchat.domain.treat.TreatStatus
import app.vaultchat.ui.components.AppIcons
import app.vaultchat.ui.permissions.PermissionPreferences
import app.vaultchat.ui.theme.Ref
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class TreatsState(
    val loading: Boolean = true,
    val failed: Boolean = false,
    val counts: TreatCounts = TreatCounts(),
    val items: List<Treat> = emptyList(),
    /** Photos read so far, by treat id. */
    val photos: Map<String, ImageBitmap> = emptyMap(),
    /** A treat whose photo is being sent or decided. */
    val busy: String? = null,
    /** A short message after something did not work. */
    val notice: Int? = null,
)

/** The pair's Party, Date and Gift buckets (D-34), kept fresh by live signals. */
class TreatsViewModel(private val repo: TreatRepository, private val signals: RealtimeSignals?, private val connectionId: String) : ViewModel() {
    private val _state = MutableStateFlow(TreatsState())
    val state: StateFlow<TreatsState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            pollWithSignals(signals, { it is RealtimeSignal.TreatChanged && it.connectionId == connectionId }, pollMs = 15_000, signalledPollMs = 60_000) {
                load()
                true
            }
        }
    }

    private suspend fun load() {
        when (val r = repo.list(connectionId)) {
            is TreatResult.Ok -> {
                _state.update { it.copy(loading = false, failed = false, counts = r.value.counts, items = r.value.items) }
                // Photos that went away (a rejected one) are forgotten; new ones are read.
                val withPhoto = r.value.items.filter { it.hasPhoto }.map { it.id }.toSet()
                _state.update { s -> s.copy(photos = s.photos.filterKeys { it in withPhoto }) }
                for (id in withPhoto) if (id !in _state.value.photos) loadPhoto(id)
            }
            is TreatResult.Failed -> _state.update { it.copy(loading = false, failed = it.items.isEmpty()) }
        }
    }

    private fun loadPhoto(id: String) {
        viewModelScope.launch {
            val bytes = (repo.photo(id) as? TreatResult.Ok)?.value ?: return@launch
            val image = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() } ?: return@launch
            _state.update { it.copy(photos = it.photos + (id to image)) }
        }
    }

    fun submit(treat: Treat, jpeg: ByteArray, onDone: () -> Unit) = act(treat) {
        when (repo.submit(treat.id, jpeg)) {
            is TreatResult.Ok -> onDone()
            is TreatResult.Failed -> _state.update { it.copy(notice = R.string.treat_send_failed) }
        }
    }

    fun approve(treat: Treat) = act(treat) {
        if (repo.approve(treat.id) is TreatResult.Failed) _state.update { it.copy(notice = R.string.treat_action_failed) }
    }

    fun reject(treat: Treat) = act(treat) {
        if (repo.reject(treat.id) is TreatResult.Failed) _state.update { it.copy(notice = R.string.treat_action_failed) }
    }

    fun noticeShown() = _state.update { it.copy(notice = null) }

    private fun act(treat: Treat, block: suspend () -> Unit) {
        if (_state.value.busy != null) return
        _state.update { it.copy(busy = treat.id) }
        viewModelScope.launch {
            block()
            load()
            _state.update { it.copy(busy = null) }
        }
    }
}

/**
 * The buckets with one person (D-34): Party, Date and Gift with done/total, then each item. The loser takes a
 * celebration photo with the camera; the winner approves or rejects it.
 */
@Composable
fun TreatsScreen(viewModel: TreatsViewModel, peerName: String, permissionPreferences: PermissionPreferences, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var filter by remember { mutableStateOf<TreatKind?>(null) }
    var camera by remember { mutableStateOf<Treat?>(null) }
    var viewing by remember { mutableStateOf<ImageBitmap?>(null) }
    // Photos of the two of them: no screenshots, like the chats (D-23; not a guarantee).
    val context = LocalContext.current
    DisposableEffect(context) {
        val window = context.findActivity()?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
    BackHandler(enabled = viewing != null) { viewing = null }

    val shootFor = camera
    if (shootFor != null) {
        TreatCamera(
            title = stringResource(R.string.treat_camera_title, stringResource(TreatStyle.name(shootFor.kind)), peerName),
            permissionPreferences = permissionPreferences,
            sending = state.busy == shootFor.id,
            onSend = { jpeg -> viewModel.submit(shootFor, jpeg) { camera = null } },
            onClose = { camera = null },
        )
        return
    }

    Surface(Modifier.fillMaxSize(), color = Ref.Surface, contentColor = Ref.OnSurface) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back)) }
                Text(
                    stringResource(R.string.treat_title, peerName),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    modifier = Modifier.semantics { heading() },
                )
            }
            LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        for (kind in TreatKind.entries) {
                            BucketCard(kind, state.counts, selected = filter == kind, modifier = Modifier.weight(1f)) {
                                filter = if (filter == kind) null else kind
                            }
                        }
                    }
                }
                item {
                    Text(
                        stringResource(R.string.treat_rules),
                        color = Ref.OnSurfaceVariant,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
                val shown = state.items.filter { filter == null || it.kind == filter }.sortedWith(compareBy({ order(it) }, { -it.createdAtEpochMs }))
                when {
                    state.loading -> item { Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
                    state.failed -> item { Empty(stringResource(R.string.treat_load_failed)) }
                    shown.isEmpty() -> item { Empty(stringResource(R.string.treat_empty)) }
                    else -> items(shown, key = { it.id }) { treat ->
                        TreatCard(
                            treat = treat,
                            peerName = peerName,
                            photo = state.photos[treat.id],
                            busy = state.busy == treat.id,
                            onPhoto = { camera = treat },
                            onApprove = { viewModel.approve(treat) },
                            onReject = { viewModel.reject(treat) },
                            onView = { viewing = it },
                        )
                    }
                }
            }
        }
    }
    state.notice?.let { res ->
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), contentAlignment = Alignment.BottomCenter) {
            Text(
                stringResource(res),
                color = Color.White,
                modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(Color(0xE6202020)).clickable { viewModel.noticeShown() }.padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }
    viewing?.let { image ->
        Box(Modifier.fillMaxSize().background(Color.Black).clickable { viewing = null }, contentAlignment = Alignment.Center) {
            Image(image, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        }
    }
}

/** What needs the user first: their own photo to take, then photos to approve, then the rest, done last. */
private fun order(t: Treat): Int = when {
    t.owedByYou && t.status == TreatStatus.OWED -> 0
    !t.owedByYou && t.status == TreatStatus.SUBMITTED -> 1
    t.status == TreatStatus.DONE -> 3
    else -> 2
}

@Composable
private fun BucketCard(kind: TreatKind, counts: TreatCounts, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val color = TreatStyle.color(kind)
    val bucket = counts.of(kind)
    Column(
        modifier
            .clip(RoundedCornerShape(20.dp))
            .background(color.copy(alpha = if (selected) 0.28f else 0.13f))
            .border(if (selected) 2.dp else 0.dp, if (selected) color else Color.Transparent, RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 14.dp, horizontal = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(44.dp).clip(CircleShape).background(color), contentAlignment = Alignment.Center) {
            Icon(TreatStyle.icon(kind), contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
        }
        Text(stringResource(TreatStyle.name(kind)), fontWeight = FontWeight.Bold, fontSize = 14.sp)
        Text("${bucket.done}/${bucket.total}", color = color, fontWeight = FontWeight.Black, fontSize = 20.sp)
        LinearProgressIndicator(
            progress = { if (bucket.total == 0) 0f else bucket.done / bucket.total.toFloat() },
            color = color,
            trackColor = color.copy(alpha = 0.2f),
            modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
        )
        Text(stringResource(R.string.treat_done_label), color = Ref.OnSurfaceVariant, fontSize = 12.sp)
    }
}

@Composable
private fun TreatCard(
    treat: Treat,
    peerName: String,
    photo: ImageBitmap?,
    busy: Boolean,
    onPhoto: () -> Unit,
    onApprove: () -> Unit,
    onReject: () -> Unit,
    onView: (ImageBitmap) -> Unit,
) {
    val color = TreatStyle.color(treat.kind)
    val name = stringResource(TreatStyle.name(treat.kind))
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Ref.ContainerHigh.copy(alpha = 0.6f)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(color.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
                Icon(TreatStyle.icon(treat.kind), contentDescription = null, tint = color, modifier = Modifier.size(22.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    if (treat.owedByYou) stringResource(R.string.treat_you_owe, peerName, name) else stringResource(R.string.treat_owes_you, peerName, name),
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                )
                val status = when (treat.status) {
                    TreatStatus.OWED -> if (treat.owedByYou) stringResource(R.string.treat_status_take_photo) else stringResource(R.string.treat_status_waiting_photo, peerName)
                    TreatStatus.SUBMITTED -> if (treat.owedByYou) stringResource(R.string.treat_status_waiting_approval, peerName) else stringResource(R.string.treat_status_approve, peerName)
                    TreatStatus.DONE -> stringResource(R.string.treat_status_done)
                }
                Text(status, color = if (treat.status == TreatStatus.DONE) color else Ref.OnSurfaceVariant, fontSize = 13.sp)
                Text(
                    DateUtils.getRelativeTimeSpanString(treat.createdAtEpochMs, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString(),
                    color = Ref.OnSurfaceVariant,
                    fontSize = 12.sp,
                )
            }
            if (treat.status == TreatStatus.DONE) {
                Box(Modifier.clip(RoundedCornerShape(50)).background(color).padding(horizontal = 10.dp, vertical = 4.dp)) {
                    Icon(AppIcons.Done, contentDescription = stringResource(R.string.treat_status_done), tint = Color.White, modifier = Modifier.size(18.dp))
                }
            }
        }
        if (treat.hasPhoto) {
            Box(
                Modifier.fillMaxWidth().height(220.dp).clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(alpha = 0.08f))
                    .clickable(enabled = photo != null) { photo?.let(onView) },
                contentAlignment = Alignment.Center,
            ) {
                if (photo != null) {
                    Image(photo, contentDescription = stringResource(R.string.treat_photo_description, name), contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                } else {
                    CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
                }
            }
        }
        when {
            treat.owedByYou && treat.status == TreatStatus.OWED -> Button(
                onClick = onPhoto,
                enabled = !busy,
                colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = Color.White),
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.treat_take_photo)) }
            !treat.owedByYou && treat.status == TreatStatus.SUBMITTED -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = onReject, enabled = !busy, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.treat_reject)) }
                Button(
                    onClick = onApprove,
                    enabled = !busy,
                    colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = Color.White),
                    modifier = Modifier.weight(1f),
                ) { Text(stringResource(R.string.treat_approve)) }
            }
            else -> Unit
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = color)
    }
}

@Composable
private fun Empty(text: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 32.dp, horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, color = Ref.OnSurfaceVariant, textAlign = TextAlign.Center)
        Spacer(Modifier.height(4.dp))
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
