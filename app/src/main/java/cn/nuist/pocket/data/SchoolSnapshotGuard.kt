package cn.nuist.pocket.data

internal data class SchoolSnapshotToken(val track: StudentTrack, val selectionRevision: Long, val dataRevision: Long)
internal data class SchoolSessionToken(val track: StudentTrack, val selectionRevision: Long, val accountRevision: Long, val verification: Long)

/** A type can change away and back while IO runs; compare the data revision as well. */
internal class SchoolSnapshotGuard {
    private val lock = Any()
    private var selectionRevision = 0L
    private val dataRevisions = StudentTrack.entries.associateWith { 0L }.toMutableMap()
    private val accountRevisions = StudentTrack.entries.associateWith { 0L }.toMutableMap()
    private val verifications = StudentTrack.entries.associateWith { 0L }.toMutableMap()

    fun capture(currentTrack: () -> StudentTrack): SchoolSnapshotToken = synchronized(lock) {
        val track = currentTrack()
        SchoolSnapshotToken(track, selectionRevision, dataRevisions.getValue(track))
    }

    fun mutate(track: StudentTrack? = null, action: () -> Unit) = synchronized(lock) {
        try { action() } finally {
            if (track == null) selectionRevision++ else dataRevisions[track] = dataRevisions.getValue(track) + 1
        }
    }

    fun publish(token: SchoolSnapshotToken, currentTrack: () -> StudentTrack, action: () -> Unit): Boolean = synchronized(lock) {
        if (token.selectionRevision != selectionRevision || token.track != currentTrack() ||
            token.dataRevision != dataRevisions.getValue(token.track)) false else { action(); true }
    }

    fun captureSession(currentTrack: () -> StudentTrack): SchoolSessionToken = synchronized(lock) {
        val track = currentTrack()
        SchoolSessionToken(track, selectionRevision, accountRevisions.getValue(track), verifications.getValue(track))
    }

    fun resetSession(track: StudentTrack, action: () -> Unit) = mutate(track) {
        accountRevisions[track] = accountRevisions.getValue(track) + 1
        action()
    }

    fun markVerified(track: StudentTrack) = synchronized(lock) {
        verifications[track] = verifications.getValue(track) + 1
    }

    fun <T> withSession(token: SchoolSessionToken, currentTrack: () -> StudentTrack,
                        requireUnchangedVerification: Boolean = false, action: () -> T): T? = synchronized(lock) {
        if (token.selectionRevision != selectionRevision || token.track != currentTrack() ||
            token.accountRevision != accountRevisions.getValue(token.track) ||
            (requireUnchangedVerification && token.verification != verifications.getValue(token.track))) null
        else action()
    }
}

internal val schoolSnapshots = SchoolSnapshotGuard()
