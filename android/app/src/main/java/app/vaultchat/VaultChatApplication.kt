package app.vaultchat

import android.app.Application
import app.vaultchat.platform.CrashLog
import app.vaultchat.platform.push.Push
import kotlin.concurrent.thread

/** How the temporary snap videos are named (SnapCamera, SnapViewer, GalleryMedia). */
private val LEFT_BEHIND = listOf("snap-", "view-", "gallery-")

class VaultChatApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        container = AppContainer(this)
        Push.init(this)
        // Alarms can be lost with the app's process on some phones; setting them again costs nothing.
        container.reminders.schedule()
        container.clock.schedule()
        container.emiReminders.schedule()
        // Videos of snaps left behind when the app was closed in the middle of showing or making one.
        thread {
            cacheDir.listFiles { f -> f.isFile && f.name.endsWith(".mp4") && LEFT_BEHIND.any(f.name::startsWith) }?.forEach { it.delete() }
        }
    }
}
