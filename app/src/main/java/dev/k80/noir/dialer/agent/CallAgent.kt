package dev.k80.noir.dialer.agent

import android.content.Context
import android.os.ParcelFileDescriptor
import android.telecom.Call
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.call.Calls
import dev.k80.noir.dialer.call.LiveCall
import dev.k80.noir.dialer.call.Ringer
import dev.k80.noir.dialer.data.Recording
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.data.Talk
import dev.k80.noir.dialer.link.IPhoneHelper
import dev.k80.noir.dialer.link.M4aFile
import dev.k80.noir.dialer.record.AppLink
import dev.k80.noir.dialer.record.HelperLink
import dev.k80.noir.dialer.rules.AgentAccess
import dev.k80.noir.dialer.rules.Plan
import dev.k80.noir.dialer.rules.Proof
import dev.k80.noir.talk.INoirTalk
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Seconds a caller may wait in silence for agent screening before the failsafe rings the phone.
 * With a healthy NOIR the agent locks in within a few seconds, so this rarely fires; if the
 * agent never locks in, the phone rings as usual and a person can answer.
 */
private const val SCREEN_FAILSAFE_SECONDS = 8L

/** Puts the agent on a call: gets NOIR and the helper ready, answers, lets it talk, and keeps what was said. */
class CallAgent(private val context: Context) {
    enum class Phase { IDLE, PREPARING, TALKING, ASKING_USER }
    data class State(
        val call: Int = 0,
        val phase: Phase = Phase.IDLE,
        val lines: List<Line> = emptyList(),
        val facts: Facts = Facts(),
        val problem: String = "",
        val queuedCount: Int = 0,
        /** The agent could not speak, so the caller waits with music. */
        val waits: Boolean = false,
    )

    class NotReady(message: String) : IOException(message)
    private class Ready(val talk: INoirTalk, val info: NoirInfo, val helper: IPhoneHelper)
    private class QueuedCall(val call: LiveCall, val role: Role)

    val state = MutableStateFlow(State())
    val noir = NoirLink(context)
    private val helper = HelperLink(context)
    private val app get() = PhoneApp.of(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val ringer = Ringer(context)

    /** Lets a call ring after all that was kept silent for the agent. */
    @Volatile var ringLoud: (Int) -> Unit = {}

    /** The user speaks for themselves again. */
    @Volatile var backToUser: (Int) -> Unit = {}

    @Volatile private var job: Job? = null
    @Volatile private var holder = 0
    @Volatile private var taken = false
    @Volatile private var asking: CompletableDeferred<Boolean>? = null
    private val waiting = HashMap<Int, Job>()
    private val queue = ArrayDeque<QueuedCall>()

    fun handles(call: Int) = holder == call && job?.isActive == true

    /** True while the agent is actively preparing, talking, or checking with the user on a call. */
    fun busy(): Boolean = job?.isActive == true

    /** Runs the same readiness check as an incoming call and reports timing without touching Telecom. */
    suspend fun dryRun(): String {
        if (busy()) return "Agent is currently on a call."
        val startAll = System.currentTimeMillis()
        val helperLine = run {
            val t0 = System.currentTimeMillis()
            val trouble = helper.trouble()
            if (trouble != null) return@run "Helper: $trouble"
            val ear = helper.connect(5_000) ?: return@run "Helper: unreachable (${System.currentTimeMillis() - t0} ms)"
            try {
                val ver = withTimeoutOrNull(3_000) { helper.wait { ear.version() } } ?: return@run "Helper: version timeout"
                val code = withTimeoutOrNull(9_000) { helper.wait { if (ver >= 4) ear.agentAccess() else ear.state() } } ?: 3
                val label = when (code) { 0 -> "ready"; 1 -> "manager unreachable"; 2 -> "permission denied"; else -> "audio service unavailable" }
                "Helper v$ver: $label (${System.currentTimeMillis() - t0} ms)"
            } finally {
                helper.release()
            }
        }
        val noirLine = run {
            val t0 = System.currentTimeMillis()
            val talk = noir.connect(8_000) ?: return@run "NOIR: unreachable (${System.currentTimeMillis() - t0} ms)"
            try {
                val info = withTimeoutOrNull(12_000) { noir.info(talk) } ?: return@run "NOIR: timed out (${System.currentTimeMillis() - t0} ms)"
                val missing = if (info.missing.isEmpty()) "all models ready" else "missing: ${info.missing.joinToString()}"
                "NOIR: $missing (${System.currentTimeMillis() - t0} ms)"
            } finally {
                noir.release()
            }
        }
        return """$helperLine
$noirLine
Total: ${System.currentTimeMillis() - startAll} ms"""
    }

    /** For a call that has just begun to ring. True if it should stay silent for now. */
    fun offered(call: LiveCall, plan: Plan): Boolean {
        if (plan == Plan.SCREEN) return start(call, Role.SCREEN)
        if (plan == Plan.RING_THEN_AGENT) synchronized(waiting) {
            waiting[call.id] = scope.launch {
                val begin = System.currentTimeMillis()
                try {
                    // NOIR may take seconds to start, so it is woken as soon as the phone rings.
                    if (job?.isActive != true) noir.connect(8_000)
                    delay((app.settings.text(Settings.AGENT_SECONDS).toLongOrNull() ?: 18).coerceIn(5, 60) * 1000 - (System.currentTimeMillis() - begin))
                    if (now(call.id)?.ringing == true) start(call, Role.VOICEMAIL)
                } finally {
                    if (job?.isActive != true) noir.release()
                }
            }
        }
        return false
    }

    /** The button on the call screen. */
    fun hand(call: LiveCall) { app.musicHold.stop(); start(call, if (call.ringing) Role.VOICEMAIL else Role.HANDED) }

    /** The user wants the call back, or takes the one that the agent offers. */
    fun takeOver() {
        taken = true
        if (asking?.complete(true) != true) job?.cancel()
    }

    /** The user has no time for the caller. The agent goes on alone. */
    fun notNow() { asking?.complete(false) }

    fun gone(call: Int) {
        synchronized(waiting) { waiting.remove(call)?.cancel() }
        synchronized(queue) {
            queue.removeAll { it.call.id == call }
            state.update { it.copy(queuedCount = queue.size) }
        }
        if (holder == call) { asking?.complete(false); job?.cancel() }
    }

    private fun now(id: Int) = Calls.all.value.firstOrNull { it.id == id && !it.over }

    @Synchronized
    private fun start(call: LiveCall, role: Role): Boolean {
        if (call.emergency) return false
        if (job?.isActive == true) {
            if (holder != call.id) {
                synchronized(queue) {
                    if (queue.none { it.call.id == call.id }) queue.addLast(QueuedCall(call, role))
                    state.update { it.copy(queuedCount = queue.size) }
                }
            }
            return true
        }
        holder = call.id
        taken = false
        val queuedNow = synchronized(queue) { queue.size }
        state.value = State(call.id, Phase.PREPARING, queuedCount = queuedNow)
        job = scope.launch {
            val me = coroutineContext[Job]
            // Failsafe: a silenced screening call must never wait on a stuck agent. If the
            // agent has not locked in within SCREEN_FAILSAFE_SECONDS, let the call ring
            // audibly so a person can answer. Cancels with the job (taken, gone, or done).
            val failsafe = if (role == Role.SCREEN) launch {
                delay((SCREEN_FAILSAFE_SECONDS + if (rescues()) 4 else 0) * 1000)
                if (now(call.id)?.ringing == true && state.value.phase == Phase.PREPARING) ringLoud(call.id)
            } else null
            var problem = ""
            try {
                talk(call, role)
            } catch (over: CancellationException) {
                if (now(call.id) == null || taken) throw over
                problem = over.message ?: "?"
            } catch (wrong: Exception) {
                problem = wrong.message ?: wrong.javaClass.simpleName
                // The caller already hears the line, but nobody speaks. Now only the user can help.
                if (role != Role.HANDED && now(call.id)?.ringing == false && !fetch(call, state.value.facts)) now(call.id)?.let(Calls::hangUp)
            } finally {
                failsafe?.cancel()
                withContext(NonCancellable) {
                    ringer.stop()
                    noir.release()
                    helper.release()
                    if (now(call.id)?.ringing == false) { Calls.mute(false); backToUser(call.id) }
                    state.update { it.copy(phase = Phase.IDLE, waits = false, problem = problem, queuedCount = synchronized(queue) { queue.size }) }
                    // Whatever fails, a person at the other end must not be lost.
                    if (problem.isNotEmpty() && now(call.id)?.ringing == true) ringLoud(call.id)
                    // This job counts as busy until it is over, so the next caller has to wait for its end, or would only be queued again.
                    val withUser = taken && now(call.id) != null
                    scope.launch { me?.join(); serveNext(withUser) }
                }
            }
        }
        return true
    }

    /** While the user speaks for themselves, the agent must not put them on hold for the next caller. */
    private fun serveNext(withUser: Boolean) {
        if (job?.isActive == true) return
        if (withUser) releaseQueue() else drainNextQueued()?.let { start(it.first, it.second) }
        state.update { it.copy(queuedCount = synchronized(queue) { queue.size }) }
    }

    /** Those who wait for the agent ring like any other second call. */
    private fun releaseQueue() {
        val all = synchronized(queue) { queue.toList().also { queue.clear() } }
        for (one in all) if (now(one.call.id)?.ringing == true) ringLoud(one.call.id)
    }

    private fun drainNextQueued(): Pair<LiveCall, Role>? = synchronized(queue) {
        while (queue.isNotEmpty()) {
            val candidate = queue.removeFirst()
            val live = now(candidate.call.id)
            if (live != null && (candidate.role == Role.HANDED || live.ringing)) {
                return live to candidate.role
            }
        }
        null
    }

    /** Whether the agent could answer now. Checks helper and NOIR in parallel to cut cold-start latency. */
    private fun hasValidatedNetwork(): Boolean {
        val cm = app.getSystemService(android.net.ConnectivityManager::class.java) ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private suspend fun ready(): Ready = coroutineScope {
        fun no(text: Int, vararg what: Any): Nothing = throw NotReady(context.getString(text, *what))
        when (helper.trouble()) {
            AppLink.Trouble.MISSING -> no(R.string.helper_missing)
            AppLink.Trouble.FOREIGN -> no(R.string.helper_foreign)
            null -> Unit
        }
        val helperTask = async {
            val ear = helper.connect(5_000) ?: no(R.string.record_no_answer)
            val version = withTimeoutOrNull(3_000) { helper.wait { ear.version() } } ?: no(R.string.record_no_answer)
            if (version < 3) no(R.string.helper_old)
            val access = withTimeoutOrNull(9_000) {
                helper.wait { if (version >= 4) ear.agentAccess() else ear.state() }
            } ?: no(R.string.agent_helper_audio_unavailable)
            when (access) {
                0 -> Unit
                1 -> no(R.string.agent_helper_manager_unreachable)
                2 -> no(R.string.agent_helper_permission)
                else -> no(R.string.agent_helper_audio_unavailable)
            }
            ear
        }
        val noirTask = async {
            val talk = noir.connect(8_000) ?: no(R.string.noir_missing)
            val info = withTimeoutOrNull(12_000) { noir.info(talk) } ?: no(R.string.noir_silent)
            if (info.missing.isNotEmpty()) no(R.string.noir_incomplete, info.missing.joinToString())
            val unknown = info.online - app.settings.list(Settings.AGENT_AGREED).toSet()
            if (unknown.isNotEmpty()) no(R.string.noir_not_agreed, unknown.joinToString())
            if (info.online.isNotEmpty() && !hasValidatedNetwork()) throw NotReady("No internet connection available for online agent screening.")
            talk to info
        }
        val ear = helperTask.await()
        val (talk, info) = noirTask.await()
        Ready(talk, info, ear)
    }

    private fun rescues() = app.settings.on(Settings.AGENT_RESCUE, true)

    private suspend fun talk(call: LiveCall, role: Role) {
        val ready = if (role != Role.SCREEN || !rescues()) ready() else try {
            withTimeoutOrNull(SCREEN_FAILSAFE_SECONDS * 1000) { ready() } ?: return rescue(call, NotReady(context.getString(R.string.agent_too_slow)))
        } catch (over: CancellationException) {
            throw over
        } catch (wrong: Exception) {
            return rescue(call, wrong)
        }
        // The user may have answered or the caller given up while everything was prepared.
        val before = now(call.id) ?: return
        if (role != Role.HANDED) {
            if (!before.ringing) return
            Calls.answer(before)
            withTimeoutOrNull(10_000) { Calls.all.first { all -> all.none { it.id == call.id } || all.any { it.id == call.id && it.state == Call.STATE_ACTIVE } } } ?: throw IOException(context.getString(R.string.agent_no_line))
        }
        converse(call, role, ready)
    }

    /**
     * The agent cannot speak, but the helper can play. So the call is answered with music before the voicemail of the carrier takes it,
     * and the phone rings as long as usual. Meanwhile the agent is tried again, to take a message if nobody comes.
     */
    private suspend fun rescue(call: LiveCall, why: Exception) {
        val able = withTimeoutOrNull(3_500) {
            val ear = helper.connect(3_000) ?: return@withTimeoutOrNull false
            helper.wait { ear.version() } >= 4 && helper.wait { ear.agentAccess() } == 0
        } == true
        // Without the helper there would be only silence, so the phone rings instead.
        if (!able) throw why
        val before = now(call.id)?.takeIf { it.ringing } ?: return
        val begin = System.currentTimeMillis()
        Calls.answer(before)
        withTimeoutOrNull(10_000) { Calls.all.first { all -> all.none { it.id == call.id } || all.any { it.id == call.id && it.state == Call.STATE_ACTIVE } } } ?: throw IOException(context.getString(R.string.agent_no_line))
        if (now(call.id) == null) return
        Calls.mute(true)
        state.update { it.copy(waits = true) }
        val player = HelperPlayer(context, words(context.getString(R.string.say_still_trying)))
        val second = try {
            coroutineScope {
                val music = launch { try { player.play { } } catch (over: CancellationException) { throw over } catch (_: Exception) { } }
                val again = async { var made: Ready? = null; while (made == null) made = try { ready() } catch (over: CancellationException) { throw over } catch (_: Exception) { delay(3_000); null }; made }
                val taken = fetch(call, Facts())
                val made = if (taken) null else withTimeoutOrNull(5_000) { again.await() }
                again.cancel()
                music.cancel()
                if (taken) return@coroutineScope null
                made ?: throw why
            }
        } catch (wrong: Exception) {
            withContext(NonCancellable) { keep(call, Role.SCREEN, app.people.label(call.number), Outcome(if (taken) Ending.TAKEN else Ending.TROUBLE, Facts(), emptyList()), begin, File(app.recorder.folder, "none"), 0) }
            if (wrong is CancellationException) throw wrong
            now(call.id)?.let(Calls::hangUp)
            return
        } finally {
            withContext(NonCancellable) { withTimeoutOrNull(3_000) { runCatching { player.end() } } }
        }
        state.update { it.copy(waits = false) }
        if (second != null) converse(call, Role.VOICEMAIL, second)
    }

    /** A sentence that was spoken in an earlier call and kept. NOIR may be the one that is missing now. */
    private fun words(text: String): ByteArray? = runCatching {
        val all = VoiceCache(File(context.cacheDir, "voice"), setOf(text)).open(text)?.use { it.readBytes() } ?: return null
        AgentTape.convert(all.copyOfRange(4, all.size), (0..3).fold(0) { sum, i -> sum or ((all[i].toInt() and 0xFF) shl (8 * i)) })
    }.getOrNull()

    /** The agent speaks with the caller of a call that is already open. */
    private suspend fun converse(call: LiveCall, role: Role, ready: Ready) {
        if (now(call.id) == null) return
        if (app.settings.on(Settings.AGENT_MUTE, true)) Calls.mute(true)
        // The path into the call opens a moment after the call itself.
        val open = withTimeoutOrNull(4_000) {
            repeat(10) {
                if (helper.wait { ready.helper.canTalk() }) return@withTimeoutOrNull true
                delay(300)
            }
            false
        } == true
        if (!open) throw IOException(context.getString(R.string.agent_no_line))

        val known = app.people.label(call.number)
        val trust = AgentAccess.person(call.number, app.data.trusted())?.takeIf { call.number.isNotEmpty() }
        val facts = OwnFacts(context)
        val names = listOf(ready.info.user) + app.settings.list(Settings.AGENT_USER_NAMES)
        val user = if (known != null || app.settings.on(Settings.AGENT_NAME_ALL)) ready.info.user else ""
        val setting = AgentRules.Setting(
            role, ready.info.agent, ready.info.agentPronouns, user, ready.info.userPronouns.takeIf { user.isNotEmpty() }.orEmpty(), known.orEmpty(), canConnect = role != Role.VOICEMAIL,
            allowed = trust?.let { facts.texts(it, AgentAccess.topics(call.number, call.genuine, false, listOf(it))) }.orEmpty(),
            mayAskCode = trust != null && trust.codeWord.isNotBlank() && trust.proof in setOf(Proof.EITHER, Proof.BOTH, Proof.CODE), own = app.settings.text(Settings.AGENT_PROMPT),
            language = java.util.Locale.getDefault().getDisplayLanguage(java.util.Locale.ENGLISH).ifBlank { "English" },
        )
        val file = File(app.recorder.folder, DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss").format(LocalDateTime.now()) + "_agent${call.id}.m4a")
        // The file has to be kept here, or Android closes it while the tape still writes.
        val place = if (app.settings.on(Settings.AGENT_TAPE, true)) ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_READ_WRITE) else null
        val tape = place?.let { AgentTape(M4aFile(it.fileDescriptor, SpeechCutter.RATE, 32_000)) }
        val begin = System.currentTimeMillis()
        state.update { it.copy(phase = Phase.TALKING) }
        val sentences = phrases(role, ready.info, user)
        val kept = VoiceCache(File(context.cacheDir, "voice"), sentences.fixed())
        val wire = CallWire(noir, ready.talk, helper, ready.helper, tape, (app.settings.text(Settings.AGENT_PAUSE).toIntOrNull() ?: SpeechCutter.TALK_END_MILLIS).coerceIn(500, 4_000), kept, { OwnSound.of(context, it) }) { fetch(call, it) }
        var outcome: Outcome? = null
        try {
            wire.open()
            outcome = AgentTalk(
                wire, { rules, question -> noir.ask(ready.talk, rules, question) }, sentences, setting, names.filter { it.isNotBlank() },
                app.settings.list(Settings.AGENT_NOT_ME), app.data.talks().filter { it.ending == Ending.NOT_ME }.map { it.facts.company }.filter { it.isNotBlank() }.distinct(),
                trust, { trust?.let { facts.texts(it, AgentAccess.topics(call.number, call.genuine, true, listOf(it))) }.orEmpty() },
                stillAfter = ringMillis() / 2, whileThinking = WaitSound.of(app.settings.text(Settings.AGENT_WAIT)),
                quietMillis = (app.settings.text(Settings.AGENT_WAIT_AFTER).toLongOrNull() ?: 8).coerceIn(2, 20) * 1000,
            ) { lines, found -> state.update { it.copy(lines = lines, facts = found) } }.run()
        } finally {
            withContext(NonCancellable) {
                wire.close()
                tape?.close()
                renew(kept)
                runCatching { place?.close() }
                val shown = state.value
                keep(call, role, known, outcome ?: Outcome(if (taken) Ending.TAKEN else if (shown.lines.any { it.caller }) Ending.MESSAGE else Ending.SILENT, shown.facts, shown.lines), begin, file, tape?.millis ?: 0)
            }
        }
        if (outcome.ending != Ending.TAKEN) now(call.id)?.let(Calls::hangUp)
    }

    /** Another voice may have been chosen since, so what was used is made anew for the next call. */
    private fun renew(kept: VoiceCache) {
        val texts = kept.used
        if (texts.isEmpty()) return
        scope.launch {
            val link = NoirLink(context)
            try {
                val talk = link.connect(8_000) ?: return@launch
                for (text in texts) {
                    // The next call comes first.
                    if (job?.isActive == true && holder != 0 && now(holder) != null) return@launch
                    withTimeoutOrNull(30_000) { link.made(talk, text) }?.let { kept.keep(text, it) }
                }
            } catch (over: CancellationException) {
                throw over
            } catch (_: Exception) {
                // The old sound is still good.
            } finally {
                link.release()
            }
        }
    }

    private fun ringMillis() = (app.settings.text(Settings.AGENT_RING).toLongOrNull() ?: 25).coerceIn(10, 60) * 1000

    private suspend fun fetch(call: LiveCall, facts: Facts): Boolean {
        val answer = CompletableDeferred<Boolean>()
        asking = answer
        state.update { it.copy(phase = Phase.ASKING_USER, facts = facts) }
        app.notifier.agentAsks(call, state.value.waits, listOf(facts.name, facts.company, facts.reason).filter { it.isNotBlank() }.joinToString(" · "))
        val accountKey = call.call.details?.accountHandle?.let { it.componentName.flattenToShortString() + "/" + it.id }
        ringer.start(accountKey)
        return try {
            withTimeoutOrNull(ringMillis()) { answer.await() } == true
        } finally {
            asking = null
            ringer.stop()
            now(call.id)?.let(app.notifier::show)
            state.update { it.copy(phase = Phase.TALKING) }
        }
    }

    private fun keep(call: LiveCall, role: Role, known: String?, outcome: Outcome, begin: Long, file: File, millis: Long) {
        val name = known ?: listOf(outcome.facts.name, outcome.facts.company).filter { it.isNotBlank() }.joinToString(", ").ifEmpty { call.number }
        val text = outcome.lines.joinToString("\n") { (if (it.caller) "" else "» ") + it.text }
        val sound = millis > 1_000 && file.length() > 0
        if (sound) {
            val made = Recording(0, file.name, call.number, name, call.incoming, begin, millis, transcript = text)
            val saved = made.copy(id = app.data.save(made))
            if (app.settings.on(Settings.UPLOAD_AGENT)) app.uploads.added(saved)
        } else file.delete()
        val talk = Talk(0, call.number, name, begin, role, outcome.ending, outcome.facts, text, if (sound) file.name else "")
        val id = app.data.save(talk)
        if (outcome.ending == Ending.MESSAGE || outcome.ending == Ending.TROUBLE) app.notifier.message(talk.copy(id = id))
    }

    private fun phrases(role: Role, info: NoirInfo, user: String): Phrases {
        fun own(key: String, usual: Int) = app.settings.text(key).ifBlank { context.getString(usual) }
        val who = context.getString(when { info.agent.isBlank() && user.isBlank() -> R.string.agent_nameless; user.isBlank() -> R.string.agent_named; info.agent.isBlank() -> R.string.agent_of; else -> R.string.agent_named_of }, info.agent, user)
        return Phrases(
            own(when (role) { Role.SCREEN -> Settings.SAY_SCREEN; Role.VOICEMAIL -> Settings.SAY_VOICEMAIL; Role.HANDED -> Settings.SAY_HANDED },
                when (role) { Role.SCREEN -> R.string.say_screen; Role.VOICEMAIL -> R.string.say_voicemail; Role.HANDED -> R.string.say_handed }).replace("{agent}", who),
            if (app.settings.on(Settings.AGENT_TAPE, true) && app.settings.on(Settings.AGENT_TELL_TAPE, true)) own(Settings.SAY_RECORDED, R.string.say_recorded) else "",
            context.getString(R.string.say_there), context.getString(R.string.say_goodbye), own(Settings.SAY_NOT_ME, R.string.say_not_me), context.getString(R.string.say_not_available),
            context.getString(R.string.say_moment), context.getString(R.string.say_again), context.getString(R.string.say_leave), context.getString(R.string.say_still_trying), own(Settings.SAY_MOMENT, R.string.say_moment),
        )
    }
}
