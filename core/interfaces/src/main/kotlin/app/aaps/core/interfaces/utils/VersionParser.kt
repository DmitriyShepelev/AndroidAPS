package app.aaps.core.interfaces.utils

/**
 * Pure helpers for parsing dotted version strings (e.g. "3.3.1.4", "1.2-RC5").
 */
object VersionParser {

    /**
     * @return up to the first 4 numeric parts of [versionString], ignoring any non-numeric suffix.
     */
    fun versionDigits(versionString: String?): IntArray {
        val digits = mutableListOf<Int>()
        versionString?.numericVersionPart().toNumberList()?.let {
            digits.addAll(it.take(4))
        }
        return digits.toIntArray()
    }

    private fun String.numericVersionPart(): String =
        "(((\\d+)\\.)+(\\d+))(\\D(.*))?".toRegex().matchEntire(this)?.groupValues?.getOrNull(1)
            ?: ""

    private fun String?.toNumberList() =
        this?.takeIf { it.isNotBlank() }?.split(".")?.map { it.toInt() }
}
