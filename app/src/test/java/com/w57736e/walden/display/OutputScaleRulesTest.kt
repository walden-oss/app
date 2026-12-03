package com.w57736e.walden.display

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OutputScaleRulesTest {
    private val dir = "/home/test/.config/"
    private val rules = OutputScaleRules(File("src/main/assets/display/output-scale.xml").readText())
    private fun detect(files: Map<String, String>, desktop: String = "", rules: OutputScaleRules = this.rules) =
        rules.detect("/home/test", mapOf("XDG_CURRENT_DESKTOP" to desktop), emptyList(), files::get) { emptySet() }

    @Test fun importedNestedOutputIgnoresDisabledNodesAndFollowsIncludes() {
        val files = mapOf(dir + "niri/config.kdl" to "include \"outputs.kdl\"",
            dir + "niri/outputs.kdl" to """
                /-output "winit" { scale 3 }
                output "eDP-1" { scale 1.25 }
                output "winit" { scale 2; /-scale 4 }
            """.trimIndent())
        assertEquals(200, detect(files))
    }

    @Test fun plasmaMatchesEnabledOutputIndices() {
        val saved = """[{"name":"outputs","data":[{"connectorName":"eDP-1","scale":1.5},{"connectorName":"DP-2","scale":3}]},
            {"name":"setups","data":[{"outputs":[{"outputIndex":0,"enabled":true},{"outputIndex":1,"enabled":false}]}]}]"""
        assertEquals(150, detect(mapOf(dir + "kwinoutputconfig.json" to saved), "KDE"))
    }

    @Test fun xfceUsesOnlyTheActiveProfile() {
        val saved = """<channel><property name="ActiveProfile" value="dock"/><property name="Default"><property name="DP">
            <property name="Active" value="true"/><property name="Scale" value="1"/></property></property>
            <property name="dock"><property name="DP"><property name="Active" value="true"/><property name="Scale" value="1.75"/>
            </property></property></channel>"""
        val path = dir + "xfce4/xfconf/xfce-perchannel-xml/displays.xml"
        assertEquals(175, detect(mapOf(path to saved), "XFCE"))
        val randr = saved.replace("<property name=\"Scale\" value=\"1.75\"/>",
            "<property name=\"Primary\" value=\"true\"/><property name=\"Scale\" value=\"0.5\"/>")
        assertEquals(200, detect(mapOf(path to randr), "XFCE"))
    }

    @Test fun ambiguousOrUnrelatedStoredOutputsDoNotPickADesktop() {
        fun monitors(vararg scales: Double) = "<monitors><configuration>" + scales.joinToString("") {
            "<logicalmonitor><scale>$it</scale></logicalmonitor>"
        } + "</configuration></monitors>"
        assertNull(detect(mapOf(dir + "monitors.xml" to monitors(2.0, 1.25))))
        val both = mapOf(dir + "monitors.xml" to monitors(1.5), dir + "weston.ini" to "[output]\nname=WL1\nscale=2")
        assertNull(detect(both))
        assertNull(detect(both, "future-desktop"))
        assertNull(rules.detect("/home/test", emptyMap(), listOf("/usr/bin/new-compositor"),
            mapOf(dir + "monitors.xml" to monitors(1.5))::get) { emptySet() })
        assertEquals(200, detect(both, "weston"))
        assertEquals(150, detect(both, "GNOME"))
    }

    @Test fun newTextFormatsCanBeDescribedEntirelyInRuleData() {
        val future = OutputScaleRules("""<rules><source format="lines" sessions="example"><path>${'$'}{HOME}/.example</path>
            <select>/lines/line[starts-with(., 'output-density ')]</select><capture>output-density ([0-9.]+)</capture>
            </source></rules>""")
        assertEquals(125, detect(mapOf("/home/test/.example" to "output-density 1.25"), "example", future))
    }
}
