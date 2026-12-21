package com.nic.lgpower.devices.webos

import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

// ── SSAP frame & keyboard focus parsers ──────────────────────────────────────

/**
 * Error text of an SSAP frame. Most failures carry it in payload.errorText, but a permission
 * failure puts it in the top-level `error` and sends an empty payload.
 */
fun frameErrorText(frame: JSONObject): String? =
    frame.optJSONObject("payload")?.optString("errorText")?.takeIf { it.isNotEmpty() }
        ?: frame.optString("error").takeIf { it.isNotEmpty() }

fun isPermissionError(message: String) =
    message.trimStart().startsWith("401") || message.contains("insufficient permission", ignoreCase = true)

/**
 * A response frame fails when the payload says returnValue false, or when it carries a top-level
 * `error` without returnValue true: a TV that adds a stray error to a good reply must not break the call.
 * Real failures (401s included) arrive as type "error" and are handled before this.
 */
fun responseFailed(frame: JSONObject): Boolean {
    val payload = frame.optJSONObject("payload")
    if (payload?.has("returnValue") == true) return !payload.optBoolean("returnValue", true)
    return frame.optString("error").isNotEmpty()
}

enum class KeyboardFocus { UNKNOWN, FIELD, NO_FIELD }

/**
 * Reads a registerRemoteKeyboard frame. Only an explicit focus:false counts as "no field": the TV
 * omits currentWidget (or its keys) when its state is not valid, and LG's IME is closed source, so
 * a missing focus key is unknown rather than a reason to show a hint.
 */
fun keyboardFocusOf(frame: JSONObject): KeyboardFocus {
    if (frame.optString("type") == "error") return KeyboardFocus.UNKNOWN
    val payload = frame.optJSONObject("payload") ?: return KeyboardFocus.UNKNOWN
    if (!payload.optBoolean("returnValue", true)) return KeyboardFocus.UNKNOWN
    val widget = payload.optJSONObject("currentWidget") ?: return KeyboardFocus.UNKNOWN
    if (!widget.has("focus")) return KeyboardFocus.UNKNOWN
    return if (widget.optBoolean("focus")) KeyboardFocus.FIELD else KeyboardFocus.NO_FIELD
}

/** The text length the TV reports for the focused field, null when the frame has none (hidden fields omit it). */
fun keyboardTextLengthOf(frame: JSONObject): Int? {
    if (frame.optString("type") == "error") return null
    val widget = frame.optJSONObject("payload")?.optJSONObject("currentWidget") ?: return null
    return if (widget.has("surroundingTextLength")) widget.optInt("surroundingTextLength") else null
}

// ── Resume check & gate ──────────────────────────────────────────────────────

internal enum class ResumeStep { PROBE, RESET }

/**
 * What the remote does with the shared connections when it comes back to the front.
 *
 * Resetting every time cost a full handshake on the first key (one to five seconds on a slow
 * Wi-Fi). The command socket is the only one the TV answers on, so one request has to come back
 * on it before it and the pointer beside it are trusted; traffic seen a moment ago proves
 * nothing, since frames buffered while the app was frozen look like fresh ones. A socket that is
 * not registered and open has nothing worth keeping.
 */
internal fun resumeStep(commandReady: Boolean): ResumeStep =
    if (commandReady) ResumeStep.PROBE else ResumeStep.RESET

/**
 * Holds key presses while a resume check decides whether the old sockets still work. A key sent
 * on a half-open pointer is lost without any error, so it waits for the verdict instead; on a
 * live link that is one round trip, usually over before the first tap.
 */
internal class ResumeGate {
    @Volatile private var current: CountDownLatch? = null

    @Synchronized fun begin(): CountDownLatch = CountDownLatch(1).also { current = it }

    fun end(check: CountDownLatch) {
        check.countDown()
        synchronized(this) { if (current === check) current = null }
    }

    /** Waits for the running check, if any, but never past [maxMs] so a stuck one can't hold keys. */
    fun await(maxMs: Long) {
        current?.await(maxMs, TimeUnit.MILLISECONDS)
    }

    val isOpen get() = current == null

    /** Runs [send] now on an open gate, else on [executor] once the verdict is in, so the caller never blocks. */
    fun runAfter(maxMs: Long, executor: Executor, send: () -> Unit) {
        if (isOpen) send() else executor.execute { await(maxMs); send() }
    }
}

/**
 * True when a reply lands on [answered] within [maxMs]. A socket that dies meanwhile ends the wait
 * early instead of at the budget.
 */
internal fun awaitReply(
    answered: CountDownLatch,
    alive: () -> Boolean,
    maxMs: Long,
    now: () -> Long = System::currentTimeMillis,
    pollMs: Long = 50L,
): Boolean {
    val until = now() + maxMs
    while (alive()) {
        val left = until - now()
        if (left <= 0) return false
        if (answered.await(minOf(left, pollMs), TimeUnit.MILLISECONDS)) return true
    }
    return false
}

/**
 * Runs the resume probe with the stale mark already set: a TV that resets the socket kills it
 * before the verdict, and the power watcher must read that as a replaced socket, not standby.
 * Only a reply clears the mark.
 */
internal inline fun probeCommand(markStale: (Boolean) -> Unit, probe: () -> Boolean): Boolean {
    markStale(true)
    return probe().also { if (it) markStale(false) }
}

/**
 * The pointer has no ping and the TV never writes on it, so a close sent while the phone dozed is
 * never heard; the only sign is how long nothing went over it. A dead one stays put because it
 * carries the retry pause.
 */
internal fun shouldReplaceIdlePointer(dead: Boolean, idleMs: Long, maxIdleMs: Long) = !dead && idleMs > maxIdleMs

/** A pointer opened since the check began is not the one it looked at and is left alone. */
internal fun <T : Any> sameSession(shared: T, seen: T?): Boolean = seen != null && shared === seen

// ── Pointer pre-open input queue ─────────────────────────────────────────────

/**
 * Input that arrives before the pointer socket is open waits here and goes out on open.
 * Not thread-safe: the owner guards it.
 *
 * Moves and scrolls describe where the cursor was a moment ago, so they are dropped once
 * stale. A click is only meaningful at the cursor position the user saw, so it follows the
 * same age limit and is also dropped behind any dropped move; a button press stands alone
 * and always survives.
 */
internal class PointerQueue(
    private val clock: () -> Long,
    private val maxFrames: Int,
    private val staleMs: Long,
) {
    enum class Kind { KEY, CLICK, MOVE, SCROLL }

    private class Frame(val text: String, val kind: Kind, val at: Long)

    private val frames = ArrayList<Frame>()
    private var tailMove: IntArray? = null
    private var droppedMove = false

    val size get() = frames.size

    fun add(kind: Kind, text: String) {
        require(kind != Kind.MOVE) { "moves go through addMove" }
        append(Frame(text, kind, clock()), merges = false)
    }

    /** Consecutive moves fold into one; the folded frame is as fresh as its newest part. */
    fun addMove(dx: Int, dy: Int) {
        val tail = tailMove
        if (tail != null) {
            tail[0] += dx; tail[1] += dy
            frames[frames.lastIndex] = Frame(moveFrame(tail[0], tail[1]), Kind.MOVE, clock())
        } else {
            append(Frame(moveFrame(dx, dy), Kind.MOVE, clock()), merges = true)
            tailMove = intArrayOf(dx, dy)
        }
    }

    /** Frames still worth sending, oldest first. Empties the queue. */
    fun drain(): List<String> {
        val now = clock()
        var movesLost = droppedMove
        val out = ArrayList<String>(frames.size)
        for (f in frames) {
            when (f.kind) {
                Kind.KEY -> out.add(f.text)
                Kind.MOVE, Kind.SCROLL ->
                    if (now - f.at > staleMs) movesLost = true else out.add(f.text)
                // A late click lands wherever the cursor is by then, not where the user tapped
                Kind.CLICK -> if (!movesLost && now - f.at <= staleMs) out.add(f.text)
            }
        }
        clear()
        return out
    }

    fun clear() {
        frames.clear()
        tailMove = null
        droppedMove = false
    }

    private fun append(frame: Frame, merges: Boolean) {
        if (!merges) tailMove = null
        if (frames.size >= maxFrames) {
            // A press can not be recreated later, a stale move can
            val idx = frames.indexOfFirst { it.kind != Kind.KEY }.takeIf { it >= 0 } ?: 0
            val evicted = frames.removeAt(idx)
            if (evicted.kind == Kind.MOVE || evicted.kind == Kind.SCROLL) droppedMove = true
            if (idx == frames.size) tailMove = null
        }
        frames.add(frame)
    }

    companion object {
        fun moveFrame(dx: Int, dy: Int) = "type:move\ndx:$dx\ndy:$dy\n\n"
    }
}

// ── Handshake attempt tracker ────────────────────────────────────────────────

/**
 * Which registration socket of one pointer session is the live one. A socket that never
 * opened is replaced once; whatever the abandoned one does afterwards (a late open, a
 * failure from being cancelled) is told apart by its number and must not touch the session.
 */
internal class HandshakeAttempts(private val maxAttempts: Int = 2) {
    private var current = 1
    private var opened = false

    @Synchronized fun number() = current

    @Synchronized fun isCurrent(attempt: Int) = attempt == current

    /** False when [attempt] was abandoned: its socket has to be closed, not used. */
    @Synchronized fun markOpened(attempt: Int): Boolean {
        if (attempt != current) return false
        opened = true
        return true
    }

    /** A failure before the upgrade finished says nothing definite about the TV, so one more try is allowed. */
    @Synchronized fun mayRetry(attempt: Int) = attempt == current && !opened && current < maxAttempts

    /** The number of the replacement attempt, or null if [attempt] is not the live unopened one or none is left. */
    @Synchronized fun retry(attempt: Int): Int? {
        if (!mayRetry(attempt)) return null
        current++
        return current
    }
}

// ── Redacted session diagnostics ─────────────────────────────────────────────

/** The one info line logged when the shared command session dies. Carries no address or key. */
internal fun sessionDeathLine(cause: String, ageMs: Long, sinceRxMs: Long?, pointer: String): String =
    "cmd session died: cause=$cause age=${ageMs}ms sinceRx=${sinceRxMs?.let { "${it}ms" } ?: "never"} pointer=$pointer"

private const val OCTET = """(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)"""
private const val V4 = """$OCTET(?:\.$OCTET){3}"""
private const val HEX = "[0-9A-Fa-f]{1,4}"

// Lookarounds keep clock times, firmware versions and "Class::method" from matching
private val ipv6 = Regex(
    """(?<![\w:.])(?:(?:$HEX:){7}$HEX|(?:$HEX:){6}$V4|(?:$HEX(?::$HEX)*)?::(?:(?:$HEX:)*$V4|$HEX(?::$HEX)*)?)(?:%[\w.~-]+)?(?![\w:])"""
)
private val ipv4 = Regex("""(?<![\w.])$V4(?::\d{1,5})?(?![\w]|\.\d)""")
private val mac = Regex("""(?<![0-9A-Fa-f:\-])(?:[0-9A-Fa-f]{2}[:\-]){5}[0-9A-Fa-f]{2}(?![0-9A-Fa-f:\-])""")

/** Exception texts name the host they failed to reach, and device addresses must not reach logs. */
internal fun scrubAddresses(text: String?): String =
    (text ?: "none").replace(mac, "<mac>").replace(ipv6, "<ip>").replace(ipv4, "<ip>")
