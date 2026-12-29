package com.baystudio.droide.core

data class DroideEditorPalette(
    val isDark: Boolean,
    val background: Int,
    val foreground: Int,
    val lineNumber: Int,
    val activeLineNumber: Int,
    val selection: Int,
    val currentLine: Int,
    val indentGuide: Int,
    val activeIndentGuide: Int,
    private val syntax: Map<DroideHighlightKind, Int>,
    /** Code colors that the theme itself defines, empty when Droide chose them. */
    val code: Map<DroideHighlightKind, Int> = emptyMap(),
) {
    /** Names, operators and separators have no color of their own. */
    fun color(kind: DroideHighlightKind): Int = syntax[kind] ?: foreground
}

/** Editor surface colors only. Global UI/terminal colors and language tokenization are independent. */
internal object EditorCodePalette {
    fun create(
        background: Int,
        foreground: Int,
        primary: Int,
        explicitColor: (String) -> Int? = { null },
        code: Map<DroideHighlightKind, Int> = emptyMap(),
    ): DroideEditorPalette {
        val math = ThemeContrastPolicy
        val dark = math.luminance(background) < 0.42
        fun explicitOr(fallback: Int, vararg keys: String): Int =
            keys.firstNotNullOfOrNull(explicitColor) ?: fallback
        // Correct defaults against the actual editor surface; retain existing explicit theme overrides.
        val syntax = (if (dark) DARK else LIGHT).mapValues { (_, color) -> math.ensureTextContrast(background, color, 4.5) }
        val bracketKeys = mapOf(DroideHighlightKind.BRACKET_1 to "editorBracketHighlight.foreground1",
            DroideHighlightKind.BRACKET_2 to "editorBracketHighlight.foreground2", DroideHighlightKind.BRACKET_3 to "editorBracketHighlight.foreground3")
        val brackets = bracketKeys.mapValues { (kind, key) -> explicitOr(syntax.getValue(kind), key) }
        return DroideEditorPalette(
            isDark = dark,
            background = background,
            foreground = foreground,
            lineNumber = explicitOr(syntax.getValue(DroideHighlightKind.COMMENT), "editorLineNumber.foreground"),
            activeLineNumber = explicitOr(foreground, "editorLineNumber.activeForeground"),
            selection = explicitOr(math.withAlpha(primary, if (dark) 0x66 else 0x44), "editor.selectionBackground"),
            currentLine = explicitOr(math.withAlpha(foreground, if (dark) 0x0D else 0x0A), "editor.lineHighlightBackground"),
            indentGuide = explicitOr(math.mix(background, foreground, if (dark) 0.17 else 0.14), "editorIndentGuide.background1", "editorIndentGuide.background"),
            activeIndentGuide = explicitOr(math.mix(background, foreground, if (dark) 0.36 else 0.30), "editorIndentGuide.activeBackground1", "editorIndentGuide.activeBackground"),
            // A theme with its own code colors decides all of them; what it leaves out is plain text.
            syntax = code.ifEmpty { syntax } + brackets,
            code = code,
        )
    }

    /** The colors that the default dark and light themes of VS Code give to each kind of token. */
    private val DARK = colors(
        keyword = 0xFF7B72, control = 0xC586C0, language = 0x569CD6, constant = 0x79C0FF, string = 0xA5D6FF, number = 0xB5CEA8, function = 0xD2A8FF, type = 0x4EC9B0,
        parameter = 0xFFA657, tag = 0x7EE787, tagMark = 0x808080, attribute = 0x9CDCFE, selector = 0xD7BA7D, cssValue = 0xCE9178, comment = 0x8B949E,
        brackets = listOf(0xFFD700, 0xDA70D6, 0x179FFF),
    )
    private val LIGHT = colors(
        keyword = 0xCF222E, control = 0xAF00DB, language = 0x0000FF, constant = 0x0550AE, string = 0x0A3069, number = 0x098658, function = 0x8250DF, type = 0x267F99,
        parameter = 0x953800, tag = 0x116329, tagMark = 0x800000, attribute = 0xE50000, selector = 0x800000, cssValue = 0x0451A5, comment = 0x57606A,
        brackets = listOf(0x0431FA, 0x319331, 0x7B3814),
    )

    private fun colors(
        keyword: Int, control: Int, language: Int, constant: Int, string: Int, number: Int, function: Int, type: Int, parameter: Int, tag: Int, tagMark: Int,
        attribute: Int, selector: Int, cssValue: Int, comment: Int, brackets: List<Int>,
    ): Map<DroideHighlightKind, Int> = mapOf(
        DroideHighlightKind.KEYWORD to keyword, DroideHighlightKind.CONTROL to control, DroideHighlightKind.CONSTANT to constant,
        DroideHighlightKind.LANGUAGE to language,
        DroideHighlightKind.STRING to string, DroideHighlightKind.REGEXP to string, DroideHighlightKind.NUMBER to number,
        DroideHighlightKind.FUNCTION to function, DroideHighlightKind.ANNOTATION to function, DroideHighlightKind.TYPE to type,
        DroideHighlightKind.PARAMETER to parameter, DroideHighlightKind.TAG to tag, DroideHighlightKind.PROPERTY to tag, DroideHighlightKind.TAG_MARK to tagMark,
        DroideHighlightKind.ATTRIBUTE to attribute, DroideHighlightKind.CSS_PROPERTY to attribute, DroideHighlightKind.SELECTOR to selector,
        DroideHighlightKind.CSS_VALUE to cssValue, DroideHighlightKind.COMMENT to comment, DroideHighlightKind.BRACKET_1 to brackets[0],
        DroideHighlightKind.BRACKET_2 to brackets[1], DroideHighlightKind.BRACKET_3 to brackets[2],
    ).mapValues { (_, color) -> color or 0xFF000000.toInt() }
}
