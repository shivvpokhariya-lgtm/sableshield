package com.sableshield.app

// JVM unit test for ScamEngine — DROP-IN ONLY. This file is NOT part of
// the app source. To run it: copy it to
//   app/src/test/java/com/sableshield/app/ScamEngineTest.kt
// and add testImplementation("junit:junit:4.13.2") to app/build.gradle.kts,
// then run: ./gradlew testDebugUnitTest
// (Needs a working Gradle build — see tests/ENVIRONMENT.md. The same
// expectations are checked WITHOUT a build by tests/verify_engine.py.)
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScamEngineTest {

    private fun full(lines: List<String>) =
        lines.joinToString(" ") { "Caller: $it" }

    @Test
    fun demoScam_is90PercentThreeFlags() {
        val v = ScamEngine.analyze(full(DemoScripts.SCAM_LINES))
        assertEquals("scam", v.type)
        assertEquals("90% SCAM RISK", v.score)
        assertEquals(3, v.flags.size)
    }

    @Test
    fun demoSafe_isLowRisk() {
        // KNOWN BASE DEFECT (2026-12-08): currently fails — the safe
        // script scores 75% SCAM RISK / 2 flags because "No, I do not need
        // any OTP, password, or PIN" trips the OTP and password/PIN rules.
        // This test documents the intended behaviour; it passes only after
        // the safe line is reworded or negation handling is added.
        val v = ScamEngine.analyze(full(DemoScripts.SAFE_LINES))
        assertEquals("safe", v.type)
        assertEquals("LOW RISK", v.score)
        assertTrue(v.flags.isEmpty())
    }

    @Test
    fun empty_isSafe() {
        val v = ScamEngine.analyze("")
        assertEquals("safe", v.type)
        assertEquals("LOW RISK", v.score)
    }

    @Test
    fun hinglishUrgency_isFlagged() {
        val v = ScamEngine.analyze("account band ho jayega, turant karo")
        assertEquals("scam", v.type)
        assertEquals(1, v.flags.size)
    }
}
