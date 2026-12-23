package app.vaultchat.data

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

/** One value kept on the phone between app starts. */
interface Kept<T> {
    fun load(): T?
    fun save(value: T?)
}

/**
 * [Kept] as a JSON file in the app's private storage. Written to a second file first and then renamed, so a phone that
 * switches off in the middle keeps the last complete version. A file that cannot be read counts as none.
 */
class JsonFile<T>(private val file: File, private val serializer: KSerializer<T>) : Kept<T> {
    private val json = Json { ignoreUnknownKeys = true }

    @Synchronized
    override fun load(): T? = try {
        if (file.exists()) json.decodeFromString(serializer, file.readText()) else null
    } catch (_: IOException) {
        null
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    @Synchronized
    override fun save(value: T?) {
        if (value == null) {
            file.delete()
            return
        }
        try {
            val next = File(file.path + ".new")
            next.outputStream().use { out ->
                out.write(json.encodeToString(serializer, value).encodeToByteArray())
                out.fd.sync()
            }
            if (!next.renameTo(file)) next.delete()
        } catch (_: IOException) {
            // A full phone: the last version stays, and the value goes on in memory.
        }
    }
}
