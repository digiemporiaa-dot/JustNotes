package app.vaultchat.domain.call

/** The small call window outside the app (owner 2026-12-28), Android's picture-in-picture. */
object CallWindowRules {
    /** Only a running video call: a voice call has nothing to show, and one that still rings is not picked up from there. */
    fun wanted(state: CallState): Boolean =
        state.kind == CallKind.VIDEO && state.phase in setOf(CallPhase.CONNECTING, CallPhase.ACTIVE, CallPhase.RECONNECTING)
}
