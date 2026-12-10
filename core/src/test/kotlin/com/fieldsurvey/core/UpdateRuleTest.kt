package com.fieldsurvey.core

import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateRuleTest {
    private val signer = setOf("ab12")
    private fun check(pkg: String = "app", certs: Set<String> = signer, code: Long = 11, announced: Int? = 11) =
        UpdateRule.refusal(pkg, "app", certs, signer, code, 10, announced)

    @Test fun aNewerBuildFromTheSameKeyIsAccepted() { assertNull(check()); assertNull(check(announced = null)) }
    @Test fun anotherAppIsRefused() { assertTrue(check(pkg = "other")!!.contains("other")) }
    @Test fun aDifferentKeyIsRefusedWithTheUninstallWarning() { assertTrue(check(certs = setOf("ff"))!!.contains("different key")) }
    @Test fun noSignerAtAllIsRefused() { assertTrue(check(certs = emptySet())!!.contains("different key")) }
    @Test fun sameOrOlderBuildIsRefused() { assertTrue(check(code = 10)!!.contains("not newer")); assertTrue(check(code = 9)!!.contains("not newer")) }
    @Test fun aBuildOtherThanTheAnnouncedOneIsRefused() { assertTrue(check(code = 12, announced = 11)!!.contains("does not match")) }
}
