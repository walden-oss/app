package com.w57736e.walden.launcher

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class DesktopEntryTest {
    private fun parse(exec: String, fields: String = "", desktops: Set<String> = emptySet()) = DesktopEntry.parse("example.desktop",
        "/usr/share/applications/example.desktop", """
            [Desktop Entry]
            Type=Application
            Name=Example
            Name[zh_CN]=示例
            Icon=example
            Exec=$exec
        """.trimIndent() + "\n" + fields, Locale.SIMPLIFIED_CHINESE, desktops, "/home/guest") {
            if (it == "example") "/usr/bin/example" else null
        }

    @Test fun expandsFieldCodesWithoutReparsingArguments() {
        val app = requireNotNull(parse("""example "one argument" "" %i %c %k %% %F %U""", "Path=/home/test"))
        assertEquals("示例", app.name)
        assertEquals(listOf("/usr/bin/example", "one argument", "", "--icon", "example", "示例",
            "/usr/share/applications/example.desktop", "%"), app.command.argv)
        assertEquals("/home/test", app.command.workingDirectory)
    }

    @Test fun honorsDesktopEntryVisibilityAndExecutability() {
        for (field in listOf("Hidden=true", "NoDisplay=true", "TryExec=missing", "OnlyShowIn=GNOME;"))
            assertNull(parse("example", field))
        assertNull(parse("missing"))
    }

    @Test fun honorsTheConfiguredXdgDesktopForPositiveAndNegativeVisibility() {
        val desktops = setOf("Example", "GNOME")
        assertNotNull(parse("example", "OnlyShowIn=GNOME;KDE;", desktops))
        assertNull(parse("example", "NotShowIn=KDE;Example;", desktops))
        assertNotNull(parse("example", "NotShowIn=KDE;", desktops))
        assertNull(parse("example", "Type=Link"))
        assertNull(parse("example", "Type=Directory"))
    }

    @Test fun distinguishesNativeTerminalsFromVisibleDesktopServices() {
        assertTrue(requireNotNull(parse("example", "Terminal=true")).terminal)
        assertFalse(requireNotNull(parse("example --daemon", "Categories=Settings;DesktopSettings;\nStartupNotify=false")).terminal)
    }

    @Test fun rejectsMalformedCommandsAndIgnoresDesktopActions() {
        assertNull(parse("example \"unterminated"))
        assertNull(parse("example %z"))
        assertNull(parse("example bad\u0000arg"))
        assertEquals("/home/guest", parse("example")?.command?.workingDirectory)
        assertNull(parse("example", "Path=relative"))
        assertEquals(listOf("/usr/bin/example"), parse("example", "[Desktop Action Extra]\nExec=missing")?.command?.argv)
    }

    @Test fun ranksPrefixAheadOfFuzzyMatchesAndRequiresAllWords() {
        val app = requireNotNull(parse("example", "Keywords=writing;document;"))
        assertTrue(requireNotNull(app.score(listOf("exam"))) < requireNotNull(app.score(listOf("xmp"))))
        assertNotNull(app.score(listOf("xmp", "doc")))
        assertNull(app.score(listOf("xmp", "video")))
    }
}
