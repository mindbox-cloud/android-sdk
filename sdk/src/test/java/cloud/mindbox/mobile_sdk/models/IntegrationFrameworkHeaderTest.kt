package cloud.mindbox.mobile_sdk.models

import org.junit.Assert.assertEquals
import org.junit.Test

internal class IntegrationFrameworkHeaderTest {

    private val kotlinVersion = "9.8.7"
    private val nativeValue = "native; kotlin/$kotlinVersion"

    @Test
    fun `header matches the vector table shared with iOS`() {
        val vectors = listOf(
            null to nativeValue,
            "" to nativeValue,
            "   " to nativeValue,
            "flutter/3.47.8; mindbox-flutter/2.16.0" to "flutter/3.47.8; mindbox-flutter/2.16.0",
            "a".repeat(128) to "a".repeat(128),
            "a".repeat(129) to "invalid",
            "react-native/0.85.0\nX: y" to "invalid",
            "флаттер/1.0" to "invalid",
            "flutter/3.47.8, mindbox-flutter/2.16.0" to "invalid",
            "native" to nativeValue,
            "invalid" to "invalid",
            "flutter/3.47.8\n" to "invalid",
            "flutter/3.47.8\t" to "invalid",
            "flutter/3.47.8\r\n" to "invalid",
            "flutter/3.47.8\u0085" to "invalid",
            "\n" to "invalid",
            "\t" to "invalid",
            "\r\n" to "invalid",
            "\u0085" to "invalid",
            "flutter/3.47.8\u0000" to "invalid",
            "a\u0301" to "invalid",
            "\u212Aotlin/2.1.20" to "invalid",
            "flutter/\uFF13.47.8" to "invalid",
        )

        vectors.forEach { (wrapperValue, expected) ->
            assertEquals(
                "wrapper value <$wrapperValue>",
                expected,
                IntegrationFrameworkHeader.valueOf(wrapperValue, kotlinVersion),
            )
        }
    }

    @Test
    fun `every allowed character is sent unchanged`() {
        val value = "ABCxyz019 ._+-/;"

        assertEquals(value, IntegrationFrameworkHeader.valueOf(value, kotlinVersion))
    }

    @Test
    fun `kotlin part is added only when the wrapper passed nothing`() {
        assertEquals(
            "react-native/0.85.0; mindbox-react-native/2.16.0",
            IntegrationFrameworkHeader.valueOf("react-native/0.85.0; mindbox-react-native/2.16.0", kotlinVersion),
        )
        assertEquals("invalid", IntegrationFrameworkHeader.valueOf("bad\nvalue", kotlinVersion))
    }

    @Test
    fun `kotlin version is the version of the kotlin standard library in the app`() {
        assertEquals("native; kotlin/${KotlinVersion.CURRENT}", IntegrationFrameworkHeader.valueOf(null))
    }

    @Test
    fun `value stored after normalization gives the same header`() {
        assertEquals("native", IntegrationFrameworkHeader.normalize("  "))
        assertEquals(nativeValue, IntegrationFrameworkHeader.valueOf("native", kotlinVersion))
        assertEquals("invalid", IntegrationFrameworkHeader.normalize("a".repeat(129)))
        assertEquals("invalid", IntegrationFrameworkHeader.valueOf("invalid", kotlinVersion))
    }
}
