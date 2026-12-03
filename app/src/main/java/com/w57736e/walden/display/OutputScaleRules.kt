package com.w57736e.walden.display

import org.w3c.dom.Element
import org.w3c.dom.NodeList
import java.nio.file.Paths
import javax.xml.xpath.XPathConstants
import javax.xml.xpath.XPathExpression
import javax.xml.xpath.XPathFactory
import kotlin.math.roundToInt

internal class OutputScaleRules(source: String) {
    private class Rule(val sessions: Set<String>, val format: String, val paths: List<String>,
        val includes: XPathExpression?, val queries: List<XPathExpression>, val capture: Regex?, val reciprocal: Boolean)

    private val rules = ScaleDocuments.xml(source).getElementsByTagName("source").let { nodes ->
        val xpath = XPathFactory.newInstance().newXPath()
        List(nodes.length) { i ->
            val entry = nodes.item(i) as Element
            fun fields(name: String) = entry.getElementsByTagName(name).let { tags ->
                List(tags.length) { tags.item(it).textContent.trim() }
            }
            Rule(entry.getAttribute("sessions").lowercase().split(' ').toSet(), entry.getAttribute("format"),
                fields("path"), fields("include").firstOrNull()?.let(xpath::compile), fields("select").map(xpath::compile),
                fields("capture").firstOrNull()?.toRegex(), entry.getAttribute("reciprocal") == "true")
        }
    }

    fun detect(home: String, env: Map<String, String>, command: List<String>, read: (String) -> String?,
               list: (String) -> Set<String>): Int? {
        val paths = mapOf("HOME" to home, "XDG_CONFIG_HOME" to "$home/.config", "XDG_DATA_HOME" to "$home/.local/share") +
            env.filterValues { it.startsWith('/') }
        val desktops = listOf("XDG_CURRENT_DESKTOP", "XDG_SESSION_DESKTOP", "DESKTOP_SESSION")
            .flatMap { env[it].orEmpty().lowercase().split(':') }.filter(String::isNotEmpty)
        val programs = command.map { it.substringAfterLast('/').lowercase() }
        val candidates = when {
            desktops.isNotEmpty() -> rules.filter { rule -> desktops.any(rule.sessions::contains) }
            programs.isNotEmpty() -> rules.filter { rule -> programs.any(rule.sessions::contains) }
            else -> rules
        }
        val values = mutableSetOf<Int>()
        fun nodes(query: XPathExpression, document: org.w3c.dom.Document): List<String> {
            val matches = query.evaluate(document, XPathConstants.NODESET) as NodeList
            return List(matches.length) { matches.item(it).nodeValue ?: matches.item(it).textContent }
        }
        for (rule in candidates) {
            val visited = mutableSetOf<String>()
            fun scan(path: String): Boolean {
                if (visited.size >= 32 || !visited.add(path)) return false
                val text = read(path) ?: return false
                if (text.length > 256 * 1024) return true
                val document = runCatching { ScaleDocuments.read(rule.format, text) }.getOrNull() ?: return true
                for (query in rule.queries) {
                    val scales = nodes(query, document).mapNotNull {
                        val token = if (rule.capture == null) it else rule.capture.find(it)?.groupValues?.getOrNull(1)
                        token?.trim()?.toDoubleOrNull()?.let { value -> if (rule.reciprocal) 1.0 / value else value }
                            ?.takeIf { d -> d in 0.5..4.0 }?.let { d -> (100 * d).roundToInt() }
                    }
                    if (scales.isNotEmpty()) { values.addAll(scales); break }
                }
                rule.includes?.let { query ->
                    nodes(query, document).forEach {
                        val nested = Paths.get(path).parent.resolve(it).normalize()
                        if (nested.isAbsolute) scan(nested.toString())
                    }
                }
                return true
            }
            for (pattern in rule.paths) {
                val path = variable.replace(pattern) { paths[it.groupValues[1]].orEmpty() }
                if (!path.startsWith('/')) continue
                val present = if (path.endsWith("/*")) {
                    val dir = path.dropLast(2)
                    list(dir).asSequence().filter { '/' !in it }.sorted().take(32).map { scan("$dir/$it") }.toList().any { it }
                } else scan(path)
                if (present) break
            }
        }
        return values.singleOrNull()
    }

    private companion object { val variable = Regex("""\$\{([A-Z_]+)\}""") }
}
