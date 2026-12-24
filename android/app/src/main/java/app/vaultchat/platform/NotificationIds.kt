package app.vaultchat.platform

/**
 * The number of every notification of the app, in one place: two with the same number replace each other. The EMI reminder
 * shared one with the spoken water reminder, which took it away unread (found 2026-12-24).
 */
internal object NotificationIds {
    const val INCOMING_CALL = 1001
    const val MESSAGE = 1002
    const val TALK = 1003
    const val ONGOING_CALL = 1004
    const val WATER = 3701
    const val MEDICINE = 3702
    const val GIVEN = 3703
    const val WATER_ALARM = 3704
    const val NOTHING_TO_SAY = 3705
    const val EMI = 3706
    const val CLOCK = 3801
}
