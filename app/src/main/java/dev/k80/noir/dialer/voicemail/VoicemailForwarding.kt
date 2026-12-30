package dev.k80.noir.dialer.voicemail

/** Forwarding condition choices supported by carrier MMI/star codes. */
enum class ForwardMode { ALL_CONDITIONAL, NO_ANSWER, BUSY, UNREACHABLE }

data class ForwardingCarrier(
    val name: String,
    val allConditional: String? = null,
    val noAnswer: String? = null,
    val busy: String? = null,
    val unreachable: String? = null,
    val disableAll: String? = null,
    val disableNoAnswer: String? = null,
    val disableBusy: String? = null,
    val disableUnreachable: String? = null,
    val checkAll: String? = null,
    val needsLeadingOne: Boolean = false,
    val supportsDelay: Boolean = false,
    val note: String = "",
) {
    /** Returns the formatted dialer code for [mode], or empty string if unsupported. */
    fun activateCode(mode: ForwardMode, rawNumber: String, delaySeconds: Int = 0): String {
        val template = when (mode) {
            ForwardMode.ALL_CONDITIONAL -> allConditional ?: noAnswer
            ForwardMode.NO_ANSWER -> noAnswer ?: allConditional
            ForwardMode.BUSY -> busy ?: allConditional
            ForwardMode.UNREACHABLE -> unreachable ?: allConditional
        } ?: return ""
        val formatted = normalize(rawNumber)
        if (formatted.isEmpty()) return ""
        val base = template.replace("{number}", formatted)
        return if (supportsDelay && delaySeconds in setOf(5, 10, 15, 20, 25, 30) && base.startsWith("**61*") && base.endsWith("#")) {
            base.dropLast(1) + "**${delaySeconds}#"
        } else base
    }

    fun disableCode(mode: ForwardMode): String = when (mode) {
        ForwardMode.ALL_CONDITIONAL -> disableAll ?: disableNoAnswer
        ForwardMode.NO_ANSWER -> disableNoAnswer ?: disableAll
        ForwardMode.BUSY -> disableBusy ?: disableAll
        ForwardMode.UNREACHABLE -> disableUnreachable ?: disableAll
    }.orEmpty()

    private fun normalize(raw: String): String {
        val digits = raw.filter { it.isDigit() || it == '+' }.trim()
        if (digits.isEmpty()) return ""
        val stripped = digits.removePrefix("+")
        return if (needsLeadingOne && stripped.length == 10 && !stripped.startsWith("1")) "1$stripped" else stripped
    }
}

data class ForwardingCountry(
    val iso: String,
    val name: String,
    val carriers: List<ForwardingCarrier>,
)

/** Common carrier conditional call forwarding codes grouped by country. */
object VoicemailForwarding {
    private val gsmStandard = ForwardingCarrier(
        name = "Standard GSM (most carriers)",
        allConditional = "**004*{number}#",
        noAnswer = "**61*{number}#",
        busy = "**67*{number}#",
        unreachable = "**62*{number}#",
        disableAll = "##004#",
        disableNoAnswer = "##61#",
        disableBusy = "##67#",
        disableUnreachable = "##62#",
        checkAll = "*#004#",
        supportsDelay = true,
        note = "Turn Wi-Fi Calling off briefly if your carrier rejects the code, then turn it back on.",
    )

    private val tMobileUs = ForwardingCarrier(
        name = "T-Mobile",
        allConditional = "**004*{number}#",
        noAnswer = "**61*{number}#",
        busy = "**67*{number}#",
        unreachable = "**62*{number}#",
        disableAll = "##004#",
        disableNoAnswer = "##61#",
        disableBusy = "##67#",
        disableUnreachable = "##62#",
        checkAll = "*#004#",
        needsLeadingOne = true,
        supportsDelay = true,
        note = "Includes leading 1 automatically. Turn Wi-Fi Calling off while dialing if rejected.",
    )

    private val verizonUs = ForwardingCarrier(
        name = "Verizon",
        allConditional = "*71{number}",
        noAnswer = "*71{number}",
        busy = "*71{number}",
        unreachable = "*71{number}",
        disableAll = "*73",
        note = "*71 covers busy, no answer, and unreachable together. Wait for confirmation beeps.",
    )

    private val attUs = ForwardingCarrier(
        name = "AT&T Wireless",
        allConditional = "*004*{number}#",
        noAnswer = "*61*{number}#",
        busy = "*67*{number}#",
        unreachable = "*62*{number}#",
        disableAll = "##004#",
        disableNoAnswer = "#61#",
        disableBusy = "#67#",
        disableUnreachable = "#62#",
        checkAll = "*#004#",
        note = "Some AT&T plans require setting conditional forwarding in Phone settings instead of star codes.",
    )

    val countries: List<ForwardingCountry> = listOf(
        ForwardingCountry(
            iso = "US",
            name = "United States",
            carriers = listOf(
                tMobileUs,
                tMobileUs.copy(name = "Metro by T-Mobile"),
                tMobileUs.copy(name = "Mint Mobile"),
                verizonUs,
                verizonUs.copy(name = "Visible"),
                verizonUs.copy(name = "Xfinity Mobile"),
                verizonUs.copy(name = "Spectrum Mobile"),
                attUs,
                attUs.copy(name = "Cricket Wireless"),
                verizonUs.copy(name = "US Mobile (Warp)"),
                tMobileUs.copy(name = "US Mobile (Light Speed)"),
                attUs.copy(name = "US Mobile (Dark Star)"),
                ForwardingCarrier(
                    name = "Boost Mobile",
                    allConditional = "*72{number}",
                    disableAll = "*720",
                    note = "Newer Boost lines on GSM SIMs may use **004*{number}# and ##004# instead.",
                ),
                gsmStandard,
            ),
        ),
        ForwardingCountry(
            iso = "CA",
            name = "Canada",
            carriers = listOf(
                gsmStandard.copy(name = "Rogers"),
                gsmStandard.copy(name = "Fido"),
                gsmStandard.copy(name = "Bell"),
                gsmStandard.copy(name = "Virgin Plus"),
                gsmStandard.copy(name = "Telus"),
                gsmStandard.copy(name = "Koodo"),
                gsmStandard.copy(name = "Public Mobile"),
                gsmStandard.copy(name = "Freedom Mobile"),
                gsmStandard,
            ),
        ),
        ForwardingCountry(
            iso = "GB",
            name = "United Kingdom",
            carriers = listOf(
                gsmStandard.copy(name = "EE"),
                gsmStandard.copy(name = "O2"),
                gsmStandard.copy(name = "Vodafone"),
                gsmStandard.copy(name = "Three"),
                gsmStandard.copy(name = "giffgaff"),
                gsmStandard.copy(name = "VOXI"),
                gsmStandard,
            ),
        ),
        ForwardingCountry(
            iso = "AU",
            name = "Australia",
            carriers = listOf(
                gsmStandard.copy(name = "Telstra"),
                gsmStandard.copy(name = "Optus"),
                gsmStandard.copy(name = "Vodafone AU"),
                gsmStandard,
            ),
        ),
        ForwardingCountry(
            iso = "DE",
            name = "Germany",
            carriers = listOf(
                gsmStandard.copy(name = "Telekom"),
                gsmStandard.copy(name = "Vodafone DE"),
                gsmStandard.copy(name = "O2 DE"),
                gsmStandard,
            ),
        ),
        ForwardingCountry(
            iso = "FR",
            name = "France",
            carriers = listOf(
                gsmStandard.copy(name = "Orange"),
                gsmStandard.copy(name = "SFR"),
                gsmStandard.copy(name = "Bouygues Telecom"),
                gsmStandard.copy(name = "Free Mobile"),
                gsmStandard,
            ),
        ),
        ForwardingCountry(
            iso = "ES",
            name = "Spain",
            carriers = listOf(
                gsmStandard.copy(name = "Movistar"),
                gsmStandard.copy(name = "Orange ES"),
                gsmStandard.copy(name = "Vodafone ES"),
                gsmStandard,
            ),
        ),
        ForwardingCountry(
            iso = "IT",
            name = "Italy",
            carriers = listOf(
                gsmStandard.copy(name = "TIM"),
                gsmStandard.copy(name = "Vodafone IT"),
                gsmStandard.copy(name = "WindTre"),
                gsmStandard.copy(name = "iliad"),
                gsmStandard,
            ),
        ),
        ForwardingCountry(
            iso = "NL",
            name = "Netherlands",
            carriers = listOf(
                gsmStandard.copy(name = "KPN"),
                gsmStandard.copy(name = "Odido"),
                gsmStandard.copy(name = "Vodafone NL"),
                gsmStandard,
            ),
        ),
        ForwardingCountry(
            iso = "AT",
            name = "Austria",
            carriers = listOf(gsmStandard.copy(name = "A1"), gsmStandard.copy(name = "Magenta"), gsmStandard.copy(name = "Drei"), gsmStandard),
        ),
        ForwardingCountry(
            iso = "CH",
            name = "Switzerland",
            carriers = listOf(gsmStandard.copy(name = "Swisscom"), gsmStandard.copy(name = "Sunrise"), gsmStandard.copy(name = "Salt"), gsmStandard),
        ),
        ForwardingCountry(
            iso = "IE",
            name = "Ireland",
            carriers = listOf(gsmStandard.copy(name = "Vodafone IE"), gsmStandard.copy(name = "Three IE"), gsmStandard.copy(name = "eir"), gsmStandard),
        ),
        ForwardingCountry(
            iso = "NZ",
            name = "New Zealand",
            carriers = listOf(gsmStandard.copy(name = "Spark"), gsmStandard.copy(name = "One NZ"), gsmStandard.copy(name = "2degrees"), gsmStandard),
        ),
        ForwardingCountry(
            iso = "SE",
            name = "Sweden",
            carriers = listOf(gsmStandard.copy(name = "Telia"), gsmStandard.copy(name = "Tele2"), gsmStandard.copy(name = "Telenor"), gsmStandard.copy(name = "Tre"), gsmStandard),
        ),
        ForwardingCountry(
            iso = "MX",
            name = "Mexico",
            carriers = listOf(gsmStandard.copy(name = "Telcel"), gsmStandard.copy(name = "AT&T Mexico"), gsmStandard.copy(name = "Movistar MX"), gsmStandard),
        ),
        ForwardingCountry(
            iso = "BR",
            name = "Brazil",
            carriers = listOf(gsmStandard.copy(name = "Vivo"), gsmStandard.copy(name = "Claro"), gsmStandard.copy(name = "TIM BR"), gsmStandard),
        ),
        ForwardingCountry(
            iso = "JP",
            name = "Japan",
            carriers = listOf(gsmStandard.copy(name = "NTT Docomo"), gsmStandard.copy(name = "au / KDDI"), gsmStandard.copy(name = "SoftBank"), gsmStandard),
        ),
        ForwardingCountry(
            iso = "KR",
            name = "South Korea",
            carriers = listOf(gsmStandard.copy(name = "SK Telecom"), gsmStandard.copy(name = "KT"), gsmStandard.copy(name = "LG U+"), gsmStandard),
        ),
        ForwardingCountry(
            iso = "IN",
            name = "India",
            carriers = listOf(gsmStandard.copy(name = "Jio"), gsmStandard.copy(name = "Airtel"), gsmStandard.copy(name = "Vi"), gsmStandard),
        ),
        ForwardingCountry(
            iso = "XX",
            name = "Other / International GSM",
            carriers = listOf(gsmStandard),
        ),
    )

    fun byIso(iso: String): ForwardingCountry =
        countries.firstOrNull { it.iso.equals(iso, ignoreCase = true) } ?: countries.first()
}
