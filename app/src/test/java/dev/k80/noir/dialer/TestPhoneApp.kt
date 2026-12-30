package dev.k80.noir.dialer

import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/**
 * Robolectric runs unit tests on a JVM that has no AndroidKeyStore provider, so the
 * hardware-backed phone key would throw there. Unit tests seal with a fixed software
 * key instead. This class lives only in the test source set and never ships; production
 * always uses PhoneApp's default key provider (the hardware AndroidKeyStore).
 */
class TestPhoneApp : PhoneApp() {
    override val vaultKeyProvider: () -> SecretKey = { SecretKeySpec(ByteArray(32) { 7 }, "AES") }
}
