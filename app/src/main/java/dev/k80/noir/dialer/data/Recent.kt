package dev.k80.noir.dialer.data

/** The list of calls with their names. The last one is kept in memory only, so that it is there at once the next time. */
class Recent(private val calls: () -> List<LoggedCall>, private val label: (String) -> String?) {
    /** Null until it has been read once. */
    @Volatile var last: List<Pair<LoggedCall, String>>? = null
        private set

    /** Asks the contacts only once for each number, because that is what takes long. */
    fun read(): List<Pair<LoggedCall, String>> {
        val names = HashMap<String, String>()
        return calls().map { call ->
            val resolved = call.name
                .ifEmpty { names.getOrPut(call.number) { label(call.number).orEmpty() } }
                .ifEmpty { call.agentName }
                .ifEmpty { call.number }
            call to resolved
        }.also { last = it }
    }
}
