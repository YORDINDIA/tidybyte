package com.sakshammittal.tidybyte.app.localization

import com.sakshammittal.tidybyte.feature.settings.LANGUAGE_TAGS
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reads the generated resources from disk (the module directory is the working directory). Every name in `values/`
 * exists in every locale with the same placeholder types. The 21 locales match the Settings list, `locales_config.xml`
 * and `locale-filters.txt`. No em dash and no iPhone wording reaches a user (PRD §9, AND-47).
 */
class LocaleCoverageTest {
    private val res = File("src/main/res")

    /** Settings tag to the values folder the build writes. */
    private val folders = mapOf(
        "en" to "values", "ar" to "values-ar", "bn" to "values-bn", "de" to "values-de", "es" to "values-es",
        "fr" to "values-fr", "gu" to "values-gu", "iw" to "values-iw", "hi" to "values-hi", "it" to "values-it",
        "ja" to "values-ja", "kn" to "values-kn", "ko" to "values-ko", "ml" to "values-ml", "mr" to "values-mr",
        "pa" to "values-pa", "pt-BR" to "values-pt-rBR", "ru" to "values-ru", "ta" to "values-ta", "te" to "values-te",
        "zh-Hans" to "values-b+zh+Hans",
    )

    /** Resources marked translatable="false" are not localized, so the build writes no copy for them. */
    private val nameRe = Regex("""<(string|plurals) name="([^"]+)"([^>]*)>""")
    private val placeholderRe = Regex("""%(?:\d+\$)?([sd@]|lld)""")

    private fun namesIn(file: File): Map<String, String> =
        nameRe.findAll(file.readText())
            .filterNot { it.groupValues[3].contains("translatable=\"false\"") }
            .associate { it.groupValues[2] to it.groupValues[1] }

    private fun placeholdersOf(text: String): List<String> =
        placeholderRe.findAll(text).map { it.groupValues[1] }.sorted().toList()

    /** The resource files of the English folder: strings_*.xml, plus the base strings.xml if present. */
    private fun englishFiles(): List<File> =
        res.resolve("values").listFiles { f -> f.name.startsWith("strings") && f.name.endsWith(".xml") }.orEmpty().sortedBy { it.name }

    @Test
    fun everyLanguageHasAFolderAndAConfigEntry() {
        val config = File("src/main/res/xml/locales_config.xml").readText()
        for (tag in LANGUAGE_TAGS) {
            val folder = res.resolve(folders.getValue(tag))
            assertTrue("missing folder for $tag: $folder", folder.isDirectory)
            assertTrue("locales_config.xml has no $tag", config.contains("\"$tag\""))
        }
        assertEquals(21, LANGUAGE_TAGS.size)
        assertEquals(LANGUAGE_TAGS.toSet(), folders.keys)
    }

    @Test
    fun localeFiltersListTheSameFolders() {
        val filters = File("../scripts/localization/locale-filters.txt").readLines().filter { it.isNotBlank() }.toSet()
        assertEquals(setOf("en", "ar", "bn", "de", "es", "fr", "gu", "iw", "hi", "it", "ja", "kn", "ko", "ml", "mr", "pa", "pt-rBR", "ru", "ta", "te", "b+zh+Hans"), filters)
    }

    @Test
    fun everyNameInEnglishExistsInEveryLanguageWithTheSameArguments() {
        val problems = mutableListOf<String>()
        for (english in englishFiles()) {
            val englishNames = namesIn(english)
            if (englishNames.isEmpty()) continue
            val englishText = english.readText()
            for ((tag, folder) in folders) {
                if (tag == "en") continue
                val localized = res.resolve(folder).resolve(english.name)
                if (!localized.exists()) {
                    problems += "$tag: ${english.name} missing"
                    continue
                }
                val localizedNames = namesIn(localized)
                val localizedText = localized.readText()
                for ((name, kind) in englishNames) {
                    if (localizedNames[name] != kind) problems += "$tag: $name is not a $kind"
                    if (kind == "string") {
                        val en = placeholdersOf(englishText.substringAfter("name=\"$name\"").substringBefore("</string>"))
                        val other = placeholdersOf(localizedText.substringAfter("name=\"$name\"").substringBefore("</string>"))
                        if (en.size != other.size || en.sorted() != other.sorted()) problems += "$tag: $name placeholders $other, English $en"
                    }
                }
            }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun noEmDashInAnyValue() {
        val offenders = res.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".xml") && it.path.contains("/values") }
            .filter { it.readText().contains('—') }
            .map { it.path }
            .toList()
        assertTrue("em dash in: $offenders", offenders.isEmpty())
    }

    @Test
    fun noIPhoneWordingInGeneratedStrings() {
        val iphoneWording = Regex("""iPhone|iPad|iCloud|Photos app|Live Photo|Apple|Siri|App Store""")
        val offenders = res.walkTopDown()
            .filter { it.isFile && it.name.startsWith("strings") && it.name.endsWith(".xml") && it.path.contains("/values") }
            .flatMap { file -> iphoneWording.findAll(file.readText()).map { "${file.parentFile?.name}/${file.name}: ${it.value}" } }
            .toList()
        assertTrue("iPhone wording: $offenders", offenders.isEmpty())
    }
}
