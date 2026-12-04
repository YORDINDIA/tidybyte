package com.sakshammittal.tidybyte.core.analysis

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The SP7b R8 rules name obfuscated ML Kit classes. R8 does not warn when such a name stops
 * matching, so the telemetry would come back silently after an ML Kit update. This test fails first.
 */
class MlKitTelemetryRulesTest {
    private val stale = "ML Kit changed: rerun SP7b (docs/SPIKES.md) and update app/proguard-rules.pro"

    // Unit tests run with the app module as the working directory.
    private val rules = File("proguard-rules.pro").readLines().filter { it.startsWith("-assumenosideeffects") }

    @Test
    fun everyRuleNamesAnExistingMethod() {
        assertTrue("$stale: no -assumenosideeffects rules found", rules.size >= 5)
        val rule = Regex("""-assumenosideeffects class (\S+) \{ (?:public )?(?:static )?(\S+) (\w+)\(([^)]*)\); \}""")
        val problems = rules.mapNotNull { line ->
            val match = rule.matchEntire(line.trim()) ?: return@mapNotNull "cannot parse '$line'"
            val (className, returnType, name, params) = match.destructured
            val cls = runCatching { Class.forName(className, false, javaClass.classLoader) }.getOrNull()
                ?: return@mapNotNull "class $className is gone"
            val found = cls.declaredMethods.any { m ->
                m.name == name &&
                    (returnType == "***" || m.returnType.name == returnType) &&
                    (params == "..." || m.parameterTypes.map { it.name } == params.split(",").map { it.trim() })
            }
            if (found) null else "$className has no $returnType $name($params)"
        }
        assertTrue("$stale:\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun rulesMatchTheMlKitVersions() {
        val catalog = File("../gradle/libs.versions.toml").readText()
        val expected = mapOf(
            "mlkitTextRecognition" to "16.0.1",
            "mlkitImageLabeling" to "17.0.9",
            "mlkitFaceDetection" to "16.1.7",
        )
        for ((key, version) in expected) {
            val actual = Regex("""(?m)^$key\s*=\s*"([^"]+)"""").find(catalog)?.groupValues?.get(1)
            assertEquals("$stale ($key)", version, actual)
        }
    }
}
