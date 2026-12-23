package app.vaultchat.domain.wellness

/** A username as a voice should say it: "himanshu_verma12" is "himanshu verma". */
object SpokenName {
    fun of(username: String): String {
        val words = username.split(Regex("[^\\p{L}\\p{M}\\p{N}]+")).map { w -> w.trimEnd { it.isDigit() } }.filter { it.isNotEmpty() }
        return words.joinToString(" ").ifEmpty { username }
    }
}
