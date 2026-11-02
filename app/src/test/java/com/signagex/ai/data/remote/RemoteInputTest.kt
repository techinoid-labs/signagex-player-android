package com.signagex.ai.data.remote
import org.junit.Assert.*
import org.junit.Test
class RemoteInputTest {
    @Test fun shellTextIsLiteral() {
        assertEquals("input text 'hello%s\$HOME'", RemoteInput.rootText("hello \$HOME"))
        assertEquals("'a'\"'\"'b'", RemoteInput.quote("a'b"))
        assertEquals("input text '\$(touch%s/tmp/no)'", RemoteInput.rootText("\$(touch /tmp/no)"))
    }
    @Test fun unsupportedRootTextFailsExplicitly() {
        for (text in listOf("中文", "a\nb", "literal%s", "x".repeat(513), "\u0000")) {
            try { RemoteInput.rootText(text); fail("Must reject unsupported root text") } catch (_: IllegalArgumentException) {}
        }
    }
}
