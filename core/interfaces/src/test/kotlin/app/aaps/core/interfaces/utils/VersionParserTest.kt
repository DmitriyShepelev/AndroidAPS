package app.aaps.core.interfaces.utils

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

@Suppress("SpellCheckingInspection")
class VersionParserTest {

    @Test
    fun `should handle invalid version`() {
        assertThat(VersionParser.versionDigits("definitely not version string")).isEmpty()
    }

    @Test
    fun `should handle empty version`() {
        assertThat(VersionParser.versionDigits("")).isEmpty()
    }

    @Test
    fun `should handle null version`() {
        assertThat(VersionParser.versionDigits(null)).isEmpty()
    }

    @Test
    fun `should parse 2 digit version`() {
        assertThat(VersionParser.versionDigits("0.999-beta")).asList().containsExactly(0, 999).inOrder()
    }

    @Test
    fun `should parse 3 digit version`() {
        assertThat(VersionParser.versionDigits("6.83.93")).asList().containsExactly(6, 83, 93).inOrder()
    }

    @Test
    fun `should parse 4 digit version`() {
        assertThat(VersionParser.versionDigits("42.7.13.101")).asList().containsExactly(42, 7, 13, 101).inOrder()
    }

    @Test
    fun `should parse 4 digit version with extra`() {
        assertThat(VersionParser.versionDigits("1.2.3.4-RC5")).asList().containsExactly(1, 2, 3, 4).inOrder()
    }

    @Test
    fun `should parse version but only 4 digits are taken`() {
        assertThat(VersionParser.versionDigits("67.8.31.5.153.4.2")).asList().containsExactly(67, 8, 31, 5).inOrder()
    }
}
