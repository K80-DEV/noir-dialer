package dev.k80.noir.dialer.rules

/** Sends calls to certain numbers over a certain SIM or internet account. */
data class DialPlan(val number: String, val match: Match, val account: String)

object DialPlans {
    /** The account for this call, or null to use the default or to ask. The longest fitting number wins. */
    fun account(number: String, plans: List<DialPlan>, available: Set<String>, emergency: Boolean): String? {
        // Android itself picks the best network for emergency calls.
        if (emergency) return null
        return plans.filter { it.account in available && BlockEntry(it.number, it.match).fits(number, java.time.LocalDateTime.MIN) }
            .maxWithOrNull(compareBy({ it.match != Match.STARTS }, { Numbers.clean(it.number).length }))?.account
    }
}
