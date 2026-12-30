package dev.k80.noir.dialer.rules

/** Lightweight offline NANP (US/Canada) area-code region lookup with zero network traffic. */
object AreaCodes {
    private val map = mapOf(
        // Texas (major metros)
        "214" to "Dallas, TX", "469" to "Dallas, TX", "972" to "Dallas, TX", "945" to "Dallas, TX",
        "817" to "Fort Worth, TX", "682" to "Fort Worth, TX", "940" to "Denton / Wichita Falls, TX",
        "713" to "Houston, TX", "281" to "Houston, TX", "832" to "Houston, TX", "346" to "Houston, TX",
        "512" to "Austin, TX", "737" to "Austin, TX", "210" to "San Antonio, TX", "726" to "San Antonio, TX",
        "915" to "El Paso, TX", "361" to "Corpus Christi, TX", "806" to "Lubbock / Amarillo, TX",
        "254" to "Waco / Killeen, TX", "903" to "Tyler / Longview, TX", "956" to "McAllen / Brownsville, TX",
        // Major US metros
        "212" to "New York, NY", "646" to "New York, NY", "917" to "New York, NY", "718" to "New York, NY",
        "213" to "Los Angeles, CA", "310" to "Los Angeles, CA", "323" to "Los Angeles, CA", "818" to "Los Angeles, CA",
        "415" to "San Francisco, CA", "510" to "Oakland, CA", "408" to "San Jose, CA", "650" to "Bay Area, CA",
        "619" to "San Diego, CA", "858" to "San Diego, CA", "916" to "Sacramento, CA", "702" to "Las Vegas, NV",
        "312" to "Chicago, IL", "773" to "Chicago, IL", "630" to "Chicago Suburbs, IL",
        "305" to "Miami, FL", "786" to "Miami, FL", "407" to "Orlando, FL", "813" to "Tampa, FL", "904" to "Jacksonville, FL",
        "404" to "Atlanta, GA", "678" to "Atlanta, GA", "470" to "Atlanta, GA",
        "206" to "Seattle, WA", "425" to "Seattle Eastside, WA", "503" to "Portland, OR",
        "303" to "Denver, CO", "720" to "Denver, CO", "602" to "Phoenix, AZ", "480" to "Phoenix, AZ",
        "617" to "Boston, MA", "202" to "Washington, DC", "215" to "Philadelphia, PA", "412" to "Pittsburgh, PA",
        "615" to "Nashville, TN", "704" to "Charlotte, NC", "919" to "Raleigh, NC", "313" to "Detroit, MI",
        "612" to "Minneapolis, MN", "314" to "St. Louis, MO", "816" to "Kansas City, MO", "504" to "New Orleans, LA",
        "801" to "Salt Lake City, UT", "405" to "Oklahoma City, OK", "918" to "Tulsa, OK",
        // Toll-free
        "800" to "Toll-free", "888" to "Toll-free", "877" to "Toll-free",
        "866" to "Toll-free", "855" to "Toll-free", "844" to "Toll-free", "833" to "Toll-free",
        // Canada major metros
        "416" to "Toronto, ON", "647" to "Toronto, ON", "604" to "Vancouver, BC", "514" to "Montreal, QC",
        "403" to "Calgary, AB", "613" to "Ottawa, ON",
    )

    fun lookup(number: String): String? {
        val digits = number.filter { it in '0'..'9' }
        val area = when {
            digits.length == 11 && digits.startsWith("1") -> digits.substring(1, 4)
            digits.length == 10 -> digits.substring(0, 3)
            else -> return null
        }
        return map[area]
    }
}
