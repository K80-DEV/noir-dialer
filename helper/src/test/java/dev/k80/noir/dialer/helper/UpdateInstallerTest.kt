package dev.k80.noir.dialer.helper

import org.junit.Assert.assertEquals
import org.junit.Test

class UpdateInstallerTest {
    private val own = "dev.k80.noir.dialer.helper"
    private val dialer = "dev.k80.noir.dialer"
    private val house = setOf("k0")

    private fun problem(
        expected: String = "aa", actual: String = "aa", pkg: String = own,
        incoming: Long = 11, installed: Long? = 10,
        incomingSigners: Set<String> = house, installedSigners: Set<String> = house,
        family: Set<String> = house,
    ) = UpdateInstaller.problem(expected, actual, pkg, own, incoming, installed, incomingSigners, installedSigners, family)

    @Test fun aCheckedUpdateGoesThrough() {
        assertEquals("", problem())
    }
    @Test fun aChangedChecksumStopsIt() {
        assertEquals("the checksum did not match", problem(actual = "bb"))
        assertEquals("no checksum was given", problem(expected = ""))
    }
    @Test fun anotherPackagesApkStopsIt() {
        assertEquals("that APK is not for this helper", problem(pkg = dialer))
    }
    @Test fun anUnsignedApkStopsIt() {
        assertEquals("that APK carries no signature", problem(incomingSigners = emptySet()))
    }
    @Test fun aFreshInstallNeedsTheFamilyKey() {
        assertEquals("", problem(installed = null))
        assertEquals("that APK is not signed with the dialer's key", problem(installed = null, incomingSigners = setOf("other")))
    }
    @Test fun anOlderHelperStopsIt() {
        assertEquals("this helper is not newer", problem(incoming = 10))
    }
    @Test fun aDifferentKeyStopsIt() {
        assertEquals("that APK is signed with a different key", problem(incomingSigners = setOf("other")))
    }
}