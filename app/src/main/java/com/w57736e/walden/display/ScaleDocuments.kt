package com.w57736e.walden.display

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

internal object ScaleDocuments {
    private fun builder() = DocumentBuilderFactory.newInstance().newDocumentBuilder()
    fun xml(text: String): Document {
        require(!text.contains("<!DOCTYPE", ignoreCase = true))
        return builder().parse(InputSource(StringReader(text)))
    }

    fun read(format: String, text: String): Document {
        if (format == "xml") return xml(text)
        val doc = builder().newDocument()
        val root = doc.createElement(if (format == "kdl") "nodes" else format).also(doc::appendChild)
        when (format) {
            "json" -> json(root, JSONTokener(text).nextValue(), 0)
            "kdl" -> kdl(root, text)
            "ini" -> {
                var section = root
                for (line in text.lineSequence().map(String::trim)) when {
                    line.startsWith('[') && line.endsWith(']') ->
                        section = root.child("section").apply { setAttribute("name", line.drop(1).dropLast(1).trim()) }
                    !line.startsWith('#') && !line.startsWith(';') && '=' in line -> section.child("key").apply {
                        setAttribute("name", line.substringBefore('=').trim())
                        setAttribute("value", line.substringAfter('=').trim())
                    }
                }
            }
            "lines" -> text.lineSequence().forEach { root.child("line").textContent = it }
            else -> error("Unknown scale rule format")
        }
        return doc
    }

    private fun Element.child(tag: String) = ownerDocument.createElement(tag).also(::appendChild)
    private val jsonName = Regex("[A-Za-z_][A-Za-z0-9._-]*")
    private fun json(parent: Element, value: Any?, depth: Int) {
        require(depth < 64)
        when (value) {
            is JSONArray -> for (i in 0 until value.length()) {
                val item = parent.child("item").apply { setAttribute("index", i.toString()) }
                json(item, value.opt(i), depth + 1)
            }
            is JSONObject -> for (name in value.keys()) {
                val child = parent.child(if (jsonName.matches(name)) name else "key")
                child.setAttribute("name", name)
                json(child, value.opt(name), depth + 1)
            }
            null, JSONObject.NULL -> Unit
            else -> parent.textContent = value.toString()
        }
    }

    private val tokens = Regex("""(?s)/\*.*?\*/|//[^\n]*|/-|"(?:\\.|[^"\\])*"|[{};\n]|[^\s{};"/]+""")

    private fun kdl(root: Element, text: String) {
        val parents = mutableListOf<Element?>(root)
        var node: Element? = null
        var disabled = false
        var started = false
        for (match in tokens.findAll(text)) when (val token = match.value) {
            "{" -> {
                require(parents.size < 64)
                parents.add(node)
                node = null; started = false; disabled = false
            }
            "}", ";", "\n" -> {
                if (token == "}") { require(parents.size > 1); parents.removeAt(parents.lastIndex) }
                node = null; started = false; disabled = false
            }
            "/-" -> disabled = true
            else -> if (!token.startsWith("/*") && !token.startsWith("//")) {
                if (!started) {
                    node = if (disabled) null else parents.last()?.child("node")?.apply {
                        setAttribute("name", token.removeSurrounding("\""))
                    }
                    started = true
                } else if (!disabled && node?.hasAttribute("arg") == false) {
                    node.setAttribute("arg", token.removeSurrounding("\""))
                }
                disabled = false
            }
        }
        require(parents.size == 1)
    }
}
