package dev.k80.noir.dialer.agent

import android.content.Context
import android.os.Bundle
import android.os.ParcelFileDescriptor
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.record.AppLink
import dev.k80.noir.talk.INoirTalk
import java.io.IOException
import java.io.InputStream
import kotlin.concurrent.thread

/** What NOIR has set up for the agent. */
data class NoirInfo(val agent: String, val agentPronouns: String, val user: String, val userPronouns: String, val missing: List<String>, val online: List<String>)

/** The way to NOIR, which lends its ears, its model and its voice. */
class NoirLink(private val context: Context) : AppLink<INoirTalk>(context, listOf("dev.k80.noir.android"), "com.newoether.agora.call.TalkService", INoirTalk.Stub::asInterface) {
    suspend fun info(talk: INoirTalk): NoirInfo = facts(wait { talk.about() })

    /** Without an answer nothing is known, also not that nothing is missing. */
    internal fun facts(answer: Bundle?): NoirInfo = (answer ?: throw IOException(context.getString(R.string.noir_silent))).let {
        fun text(key: String) = it.getString(key).orEmpty()
        NoirInfo(text("agent"), text("agent_pronouns"), text("user"), text("user_pronouns"), it.getStringArrayList("missing").orEmpty(), it.getStringArrayList("online").orEmpty())
    }

    suspend fun hear(talk: INoirTalk, sound: ByteArray): String {
        val (from, to) = ParcelFileDescriptor.createPipe()
        // A pipe is small, so it has to be filled while the other side reads.
        thread(name = "to noir") { runCatching { ParcelFileDescriptor.AutoCloseOutputStream(to).use { it.write(sound) } } }
        return words(wait { from.use { talk.hear(it) } })
    }

    suspend fun ask(talk: INoirTalk, rules: String, question: String): String = words(wait { talk.ask(rules, question) })

    /** The voice as it is made, and a way to learn afterwards what went wrong. */
    class Voice(val sound: InputStream) {
        @Volatile var problem = ""
        internal var maker: Thread? = null
        /** The sound can end before it is known whether all of it was made. */
        fun complete(): Boolean { maker?.join(3_000); return maker?.isAlive != true && problem.isEmpty() }
    }

    fun say(talk: INoirTalk, text: String): Voice {
        val (from, to) = ParcelFileDescriptor.createPipe()
        return Voice(ParcelFileDescriptor.AutoCloseInputStream(from)).also { voice ->
            voice.maker = thread(name = "voice") { voice.problem = runCatching { to.use { talk.say(text, it) } }.getOrElse { it.message ?: "?" } }
        }
    }

    /** The whole sound at once, or null. For sentences that are kept for the next call. */
    suspend fun made(talk: INoirTalk, text: String): ByteArray? = wait { say(talk, text).let { voice -> voice.sound.use { it.readBytes() }.takeIf { voice.complete() } } }

    private fun words(answer: Bundle): String {
        answer.getString("problem")?.let { throw IOException(it) }
        return answer.getString("text").orEmpty()
    }
}
