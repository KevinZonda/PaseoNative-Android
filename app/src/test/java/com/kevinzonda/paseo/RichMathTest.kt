package com.kevinzonda.paseo

import com.kevinzonda.paseo.feature.media.*
import org.junit.Assert.*
import org.junit.Test

class RichMathTest {
    @Test fun delimitedTextStaysInlineNextToChinese() {
        assertEquals(RichMathSpan("a", 4, false), richMathSpanAt("值\$a\$为", 1))
        assertEquals(RichMathSpan("x", 5, false), richMathSpanAt("\\(x\\)", 0))
        assertEquals(RichMathSpan("x+y", 7, true), richMathSpanAt("\\[x+y\\]", 0))
        assertEquals(RichMathSpan("x", 7, true), richMathSpanAt("$$\nx\n$$", 0))
        assertEquals("2+2", richMathSpanAt("$2+2$", 0)?.tex)
    }

    @Test fun monetaryValuesEscapesAndStreamingFragmentsAreText() {
        listOf("$12.34 and $56.78", "$12–$15", "$12.3", "$ x $", "$5\n6$", "\\(x + y",
            "\$\$x$", "\\[x", "$2code$3", "$2 + `x` $").forEach { assertNull(it, richMathSpanAt(it, 0)) }
        assertNull(richMathSpanAt("\\$1$", 1))
        assertNull(richMathSpanAt("\\\\(abc\\)", 1))
        assertNull(richMathSpanAt("\$\$x$", 1))
        assertEquals("x\\\$y", richMathSpanAt("\$x\\\$y$", 0)?.tex)
    }

    @Test fun nativeTypesetterGetsBoundedInput() {
        assertTrue(richMathSupported("\\frac{-b\\pm\\sqrt{b^2-4ac}}{2a}"))
        assertFalse(richMathSupported("x".repeat(2049)))
        assertFalse(richMathSupported("\\frac{1}{2"))
        assertFalse(richMathSupported("{".repeat(40) + "x" + "}".repeat(40)))
        assertFalse(richMathSupported("\\text{中文}"))
        assertFalse(richMathSupported("\\color{white}x"))
    }

    @Test fun htmlIsOnlyNativeStyledText() {
        val text = richStaticHtml("<h1>Hello</h1><b onclick='bad()'>safe</b><script>bad()</script>" +
            "<a href='file:///etc/example'>plain</a><style>@import 'https://foo'</style>" +
            "<img src='content://no'><iframe>no</iframe><svg>hidden</svg><form>no</form><p>A &amp; B</p>")
        assertEquals("Hello\nsafeplain\nA & B\n", text.text)
        assertTrue(text.spanStyles.size >= 2)
        assertTrue(text.getStringAnnotations(0, text.length).isEmpty())
        assertTrue(richStaticHtml("x".repeat(65_537)).isEmpty())
    }

    @Test fun diagramIsLocalAndConfigurationCannotBeOverridden() {
        assertTrue(richDiagramAllowed("graph TB\nA --> B"))
        listOf("%%{init: {securityLevel:'loose'}}%%", "---\nconfig: {}", "flowchart TD\nclick A callback",
            "<script>alert(1)</script>", "A[<img src='bad'>]", "A[content://x]", "x".repeat(8193),
            "A[href='https://example.org']", "flowchart TD\nclassDef evil url(https://foo)").forEach {
            assertFalse(it, richDiagramAllowed(it))
        }
    }

    @Test fun diagramSourceNeverBecomesExecutableMarkup() {
        val template = "THEME_CLASS PAGE_NONCE SOURCE_BASE64"
        val source = "graph TD\nA[\"test\"] --> B"
        val result = richDiagramPage(template, source, true)
        assertTrue(result.startsWith("dark "))
        assertFalse(result.contains("test"))
        assertNotEquals(result, richDiagramPage(template, source, true))
    }
}
