package com.baystudio.droide.core

/** Which files matter to which language server when something other than its editor buffer changes. */
internal object LspDiskInputs {
    /** Servers verified to refresh from workspace/didChangeWatchedFiles, with their project files. */
    private val notified = mapOf(
        "python-pyright" to setOf("pyrightconfig.json", "pyproject.toml"),
        "gopls" to setOf("go.mod", "go.sum", "go.work"),
        "intelephense" to emptySet(),
    )
    private val projectNames = mapOf(
        LspCMakeProfile.ID to setOf("cmakepresets.json", "cmakeuserpresets.json"),
        LspNimProfile.ID to setOf("nim.cfg"),
        LspSqruffProfile.ID to setOf(".sqruff", ".sqlfluff"),
        "marksman" to setOf(".marksman.toml"),
        "terraform-ls" to setOf(".terraform.lock.hcl"),
        "buf" to setOf("buf.yaml", "buf.work.yaml", "buf.lock"),
        "zls" to setOf(".zigversion", "zls.json"),
        LspElpProfile.ID to setOf("rebar.config", "rebar.lock"),
    )
    private val projectSuffixes = mapOf(
        "terraform-ls" to setOf(".tf.json", ".tfvars.json"),
        "lemminx" to setOf(".xsd", ".dtd", ".xsl"),
        LspNimProfile.ID to setOf(".nims", ".nimble"),
        LspElpProfile.ID to setOf(".app.src"),
    )
    /** MSBuild evaluates these, so changing one changes what C# analysis may execute. */
    private val csharpProjectSuffixes = setOf(".csproj", ".fsproj", ".vbproj", ".proj", ".sln", ".slnx", ".slnf",
        ".props", ".targets", ".rsp")
    private val csharpProjectNames = setOf("nuget.config", "global.json", "packages.config", "packages.lock.json")
    private val csharpSources = setOf(".cs", ".csx", ".editorconfig", ".globalconfig")
    private val skippedFolders = setOf("node_modules", "site-packages", "__pycache__", "intermediates", "obj")

    private val elp = LanguageServerRegistry.builtIns.single { it.id == LspElpProfile.ID }
    private val followed = LanguageServerRegistry.builtIns.filter(::follows)
    private val extensions = followed.flatMapTo(hashSetOf()) { it.extensions }
    private val names = followed.flatMapTo(csharpProjectNames.toHashSet()) { spec ->
        spec.filenames.map(String::lowercase) + projectNames[spec.id].orEmpty() + notified[spec.id].orEmpty() }
    private val suffixes = (projectSuffixes.values.flatten() + csharpProjectSuffixes + csharpSources).distinct()

    fun notifies(spec: LanguageServerSpec) = spec.source == "built-in" && spec.id in notified
    fun follows(spec: LanguageServerSpec) = notifies(spec) || LspServerProfiles.refreshAfterPersistedMutation(spec)
    fun skipsFolder(name: String) = name.startsWith('.') || name in skippedFolders

    fun tracks(name: String): Boolean = name.lowercase().let { leaf ->
        leaf.substringAfterLast('.', "") in extensions || leaf in names || suffixes.any(leaf::endsWith)
    }

    fun affects(spec: LanguageServerSpec, path: String): Boolean = leaf(path).let { leaf ->
        leaf.substringAfterLast('.', "") in spec.extensions || spec.filenames.any { it.equals(leaf, true) } ||
            leaf in projectNames[spec.id].orEmpty() || leaf in notified[spec.id].orEmpty() ||
            projectSuffixes[spec.id].orEmpty().any(leaf::endsWith)
    }

    fun affectsElp(path: String) = affects(elp, path)
    fun isCSharpProject(path: String) = leaf(path).let { leaf -> leaf in csharpProjectNames || csharpProjectSuffixes.any(leaf::endsWith) }
    fun isCSharpSource(path: String) = leaf(path).let { leaf -> csharpSources.any(leaf::endsWith) }

    private fun leaf(path: String) = path.substringAfterLast('/').lowercase()
}
