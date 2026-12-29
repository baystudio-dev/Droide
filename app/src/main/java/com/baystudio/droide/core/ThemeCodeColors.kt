package com.baystudio.droide.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The `tokenColors` of a VS Code theme, translated to the kinds of token Droide knows. */
internal class ThemeCodeColors private constructor(private val rules: List<Rule>) {
    private class Rule(val leaf: String, val parents: List<String>, val color: Int)

    /** Text without a rule of its own. */
    val foreground: Int? get() = rules.lastOrNull { it.leaf.isEmpty() }?.color

    /** Rules of a theme that includes this one win over equal rules here. */
    operator fun plus(other: ThemeCodeColors) = ThemeCodeColors((rules + other.rules).takeLast(MAX_RULES))

    /** Empty for a theme without code colors. A kind that is missing otherwise has the color of plain text. */
    fun kinds(): Map<DroideHighlightKind, Int> {
        if (rules.none { it.leaf.isNotEmpty() }) return emptyMap()
        return scopes.mapNotNull { (kind, candidates) -> candidates.firstNotNullOfOrNull(::colorOf)?.let { kind to it } }.toMap()
    }

    /** The longest matching scope wins, then the one with more parents, then the later one. */
    private fun colorOf(path: String): Int? {
        val scope = path.split(' ')
        var best: Rule? = null
        for (rule in rules) {
            if (rule.leaf.isEmpty() || !covers(rule.leaf, scope.last()) || !within(rule.parents, scope)) continue
            val current = best
            if (current == null || compareValuesBy(rule, current, { it.leaf.length }, { it.parents.size }) >= 0) best = rule
        }
        return best?.color
    }

    private fun within(parents: List<String>, scope: List<String>): Boolean {
        var at = scope.size - 2
        for (parent in parents.asReversed()) {
            while (at >= 0 && !covers(parent, scope[at])) at--
            if (at-- < 0) return false
        }
        return true
    }

    private fun covers(rule: String, scope: String) = scope.startsWith(rule) && (scope.length == rule.length || scope[rule.length] == '.')

    companion object {
        private const val MAX_RULES = 8_192
        val NONE = ThemeCodeColors(emptyList())

        fun parse(theme: JsonObject): ThemeCodeColors {
            val rules = mutableListOf<Rule>()
            for (entry in (theme["tokenColors"] as? JsonArray).orEmpty()) {
                val rule = entry as? JsonObject ?: continue
                val color = ThemeVisualParser.color(((rule["settings"] as? JsonObject)?.get("foreground") as? JsonPrimitive)?.content) ?: continue
                for (selector in selectors(rule["scope"])) {
                    if (rules.size >= MAX_RULES) return ThemeCodeColors(rules)
                    val parts = selector.split(' ').filter { it.isNotEmpty() && it != ">" }
                    if ("-" !in parts) rules += Rule(parts.lastOrNull().orEmpty(), parts.dropLast(1), color)
                }
            }
            return ThemeCodeColors(rules)
        }

        private fun selectors(scope: JsonElement?): List<String> = when (scope) {
            is JsonPrimitive -> scope.content.split(',').map(String::trim)
            is JsonArray -> scope.filterIsInstance<JsonPrimitive>().flatMap { it.content.split(',') }.map(String::trim).filter(String::isNotEmpty)
            else -> listOf("")
        }

        /** Where a grammar of VS Code puts each kind, the closest match first. */
        private val scopes = mapOf(
            DroideHighlightKind.KEYWORD to listOf("source storage.type.function", "source keyword.other"),
            DroideHighlightKind.CONTROL to listOf("source keyword.control.flow"),
            DroideHighlightKind.LANGUAGE to listOf("source constant.language.boolean", "source storage.modifier"),
            DroideHighlightKind.CONSTANT to listOf("source variable.other.constant", "source variable.language.this", "source constant.other"),
            DroideHighlightKind.STRING to listOf("source string.quoted.double"),
            DroideHighlightKind.REGEXP to listOf("source string.regexp"),
            DroideHighlightKind.NUMBER to listOf("source constant.numeric.decimal"),
            DroideHighlightKind.FUNCTION to listOf("source entity.name.function", "source support.function"),
            DroideHighlightKind.ANNOTATION to listOf("source meta.decorator entity.name.function.decorator", "source storage.type.annotation"),
            DroideHighlightKind.TYPE to listOf("source entity.name.type.class", "source support.class", "source support.type"),
            DroideHighlightKind.PARAMETER to listOf("source variable.parameter"),
            DroideHighlightKind.VARIABLE to listOf("source variable.other.readwrite"),
            DroideHighlightKind.TAG to listOf("text.html entity.name.tag.html"),
            DroideHighlightKind.TAG_MARK to listOf("text.html punctuation.definition.tag.html"),
            DroideHighlightKind.ATTRIBUTE to listOf("text.html entity.other.attribute-name.html"),
            DroideHighlightKind.PROPERTY to listOf("source.json support.type.property-name.json", "source.yaml entity.name.tag.yaml"),
            DroideHighlightKind.CSS_PROPERTY to listOf("source.css support.type.property-name.css"),
            DroideHighlightKind.SELECTOR to listOf("source.css entity.other.attribute-name.class.css", "source.css entity.name.tag.css"),
            DroideHighlightKind.CSS_VALUE to listOf("source.css support.constant.property-value.css"),
            DroideHighlightKind.COMMENT to listOf("source comment.line"),
        )
    }
}
