package com.baystudio.droide.core

import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption
import java.util.UUID
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** What one import did. Skills whose name is already taken stay as they are until the caller replaces them. */
data class SkillImport(val installed: List<Installed>, val existing: List<String>, val rejected: List<String>) {
    data class Installed(val document: SkillDocument, val files: Int)
}

/** Shares guarded workspace writes with the editor; personal skills stay in private app storage. */
class SkillManagement(
    internal val files: FileRepository,
    private val plugins: AgentPluginSource = AgentPluginSource.EMPTY,
    private val personalRoot: File? = null,
) {
    fun manager(scope: String? = null): SkillManager = (when (scope) {
        null -> SkillManager(files.root, plugins, personalRoot)
        "workspace" -> SkillManager(files.root, plugins)
        "user" -> requireNotNull(personalRoot) { "Personal skill storage is unavailable" }.let { SkillManager.personal(it) }
        else -> error("Skill scope must be workspace or user")
    }).withBundled()
    suspend fun catalog(scope: String? = null): List<SkillSummary> = withContext(Dispatchers.IO) { manager(scope).catalog() }
    suspend fun document(name: String, scope: String? = null): SkillDocument = withContext(Dispatchers.IO) {
        requireNotNull(manager(scope).document(name)) { "Skill is missing, unreadable or changed. Refresh the skill list." }
    }

    suspend fun save(markdown: String, scope: String, expectedSha256: String? = null): SkillDocument = withContext(Dispatchers.IO) {
        val name = SkillDocumentFormat.validate(markdown)
        val (repository, prefix) = storage(scope)
        val path = "$prefix$name/SKILL.md"
        val previous = if (repository.exists(path)) repository.readTextForEdit(path, SkillDocumentFormat.MAX_BYTES.toLong()) else null
        val version = DiskFileVersion.fromText(previous)
        require(if (expectedSha256 == null) !version.existed else version.existed && version.sha256 == expectedSha256) {
            "Skill already exists or changed. Read it again and provide its current SHA-256 to update it."
        }
        repository.writeTextIfUnchanged(path, markdown, version)
        stored(scope, name)
    }

    /** The library a skill can be deleted from. Built-in, plugin and other project folders keep their own owner. */
    fun removableFrom(document: SkillDocument): String {
        require(!document.bundled) { "${document.skill.name} is built into Droide and cannot be deleted" }
        return requireNotNull(document.managedScope) { "${document.skill.name} is managed by its project folder or plugin. Remove it there." }
    }

    suspend fun fileCount(document: SkillDocument): Int = withContext(Dispatchers.IO) {
        if (document.bundled) BundledAgentSkills.files(document.skill.name)?.paths()?.size ?: 1
        else Files.walk(document.bundleDirectory.toPath()).use { files -> files.filter {
            !Files.isDirectory(it, NOFOLLOW_LINKS) && !AgentWorkspacePathPolicy.internalArtifact(document.bundleDirectory.toPath().relativize(it).joinToString("/"))
        }.count().toInt() }
    }

    /** Deletes the whole folder: references, scripts and templates have no use without their SKILL.md. */
    suspend fun remove(name: String, scope: String, expectedSha256: String): Unit = withContext(Dispatchers.IO) {
        requireManagedName(name)
        val document = document(name, scope)
        require(removableFrom(document) == scope && document.version.sha256 == expectedSha256) { "Skill changed. Refresh before removing it." }
        val (repository, prefix) = storage(scope)
        val stage = "${stagingHome(scope)}/${UUID.randomUUID()}"
        val folder = repository.resolveChecked(stage)
        // One move takes the skill out of the catalog; its files are deleted where nothing discovers them.
        check(repository.move("$prefix$name", "$stage/$name")) { "Skill was not removed" }
        check(PathSecurity.deleteTreeNoFollow(folder)) { "The skill was removed, but some of its files could not be deleted" }
    }

    /** Accepts one SKILL.md, or a ZIP (also named .skill) holding any number of skill folders. */
    suspend fun importFile(input: InputStream, scope: String, replace: Boolean = false,
                           beforePublish: suspend (List<String>) -> Unit = {}): SkillImport = withContext(Dispatchers.IO) {
        input.buffered().use { source ->
            source.mark(2)
            val zip = source.read() == 'P'.code && source.read() == 'K'.code
            source.reset()
            if (zip) install(readArchive(source), scope, replace, emptyList(), beforePublish)
            else install(mapOf(ENTRY to boundedBytes(source, SkillDocumentFormat.MAX_BYTES)), scope, replace, emptyList(), beforePublish)
        }
    }

    /** [path] names a folder, SKILL.md, ZIP or chat attachment. A CLI's own [workingCopy] is searched before the project. */
    suspend fun importPath(path: String, scope: String, replace: Boolean = false, workingCopy: File? = null, owner: String? = null,
                           beforePublish: suspend (List<String>) -> Unit = {}): SkillImport = withContext(Dispatchers.IO) {
        if (path.startsWith(".droide/chat-media/")) {
            AgentMediaTools.requireManagedOwnership(files.root, path, owner)
            val attachment = AgentMediaTools.source(files.root, path, owner.orEmpty())
            return@withContext importFile(AgentMediaTools.noFollowInput(attachment), scope, replace, beforePublish)
        }
        val roots = listOfNotNull(workingCopy, files.root).map { it.canonicalFile }
        val requested = File(path)
        val (root, relative) = if (requested.isAbsolute) {
            val root = requireNotNull(roots.firstOrNull { PathSecurity.contains(it, requested) }) { "Copy the skill into the project first, then import it from there" }
            root to requested.canonicalFile.relativeTo(root).invariantSeparatorsPath
        } else {
            val relative = path.removePrefix("./").trimEnd('/')
            requireNotNull(roots.firstOrNull { File(it, relative).exists() }) { "No file or folder at $path" } to relative
        }
        val selected = if (relative.isEmpty() || relative == ".") root else PathSecurity.resolveWithin(root, safeRelative(relative))
        // Naming the entry point means its whole skill, unless that would be the entire project.
        val folder = selected.parentFile.takeIf { selected.name == ENTRY && it != root } ?: selected
        if (!folder.isDirectory) return@withContext importFile(AgentMediaTools.noFollowInput(selected), scope, replace, beforePublish)
        val reader = SkillBundleReader(root, folder)
        val links = mutableListOf<String>()
        val paths = reader.scan("", MAX_ENTRIES) { links += it }
        val skills = skillFolders(paths)
        val contents = linkedMapOf<String, ByteArray>()
        var total = 0
        for (file in paths) if (skills.any(file::startsWith)) {
            currentCoroutineContext().ensureActive()
            val bytes = reader.read(file, minOf(MAX_RESOURCE_BYTES, MAX_IMPORT_BYTES - total))
            total += bytes.size
            contents[file] = bytes
        }
        install(contents, scope, replace, links.filter { link -> skills.any(link::startsWith) }.map { "$it: symbolic link" }, beforePublish)
    }

    private suspend fun readArchive(input: InputStream): Map<String, ByteArray> {
        val contents = linkedMapOf<String, ByteArray>()
        var total = 0
        var entries = 0
        ZipInputStream(input).use { zip ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val entry = zip.nextEntry ?: break
                require(++entries <= MAX_ENTRIES) { "Skill archive contains too many entries" }
                val path = safeRelative(entry.name.trimEnd('/'))
                // A directory entry must not hide an unbounded compressed payload.
                val bytes = boundedBytes(zip, if (entry.isDirectory) 0 else minOf(MAX_RESOURCE_BYTES, MAX_IMPORT_BYTES - total), path)
                total += bytes.size
                if (!entry.isDirectory && !packagingLeftover(path))
                    require(contents.put(path, bytes) == null) { "Skill archive contains duplicate paths" }
                zip.closeEntry()
            }
        }
        require(entries > 0) { "The ZIP is empty or damaged" }
        return contents
    }

    suspend fun resources(name: String, scope: String? = null): List<String> = withContext(Dispatchers.IO) {
        val document = document(name, scope)
        if (document.bundled && BundledAgentSkills.files(name) == null) emptyList() else bundleReader(document).paths().filter { it != ENTRY }
    }

    suspend fun readResource(name: String, path: String, scope: String? = null): String = withContext(Dispatchers.IO) {
        decode(bundleReader(document(name, scope)).read(path, SkillDocumentFormat.MAX_BYTES))
    }

    /** Copies one file, or a folder with everything below it. Nothing at the destination is overwritten. */
    suspend fun copyResource(name: String, path: String, destination: String, scope: String? = null,
                             into: FileRepository = files): List<String> = withContext(Dispatchers.IO) {
        val reader = bundleReader(document(name, scope))
        val source = path.trimEnd('/')
        val folder = reader.isDirectory(source)
        val target = destination.removePrefix("./").trimEnd('/').takeUnless { folder && it == "." }.orEmpty()
        val copies = if (folder) reader.paths(source).associateWith { listOf(target, it.removePrefix("$source/")).filter(String::isNotEmpty).joinToString("/") }
            else mapOf(source to target)
        require(copies.isNotEmpty()) { "The skill folder $source has no files" }
        copies.values.forEach { file ->
            safeRelative(file)
            require(file.split('/').none { it == ".droide" || it == ".git" }) { "Choose a regular project destination" }
        }
        val taken = copies.values.filter { into.exists(it) }
        require(taken.isEmpty()) { "Nothing was copied. Already present: ${taken.take(5).joinToString()}" }
        for ((from, to) in copies) {
            val bytes = reader.read(from, MAX_RESOURCE_BYTES)
            into.writeStream(to, bytes.inputStream(), expectedBytes = bytes.size.toLong(), requireAbsent = true, executable = false)
        }
        copies.values.toList()
    }

    private suspend fun install(contents: Map<String, ByteArray>, scope: String, replace: Boolean, skipped: List<String>,
                                beforePublish: suspend (List<String>) -> Unit): SkillImport {
        val folders = skillFolders(contents.keys)
        require(folders.isNotEmpty()) { "No SKILL.md found. Import a SKILL.md, or a folder or ZIP with one or more skill folders." }
        val bundles = linkedMapOf<String, Map<String, ByteArray>>()
        val rejected = skipped.toMutableList()
        for (folder in folders) try {
            val bundle = contents.filterKeys { it.startsWith(folder) }.mapKeys { it.key.removePrefix(folder) }
                .filterKeys { !AgentWorkspacePathPolicy.internalArtifact(it) }
            require(bundle.size <= MAX_FILES) { "A skill can contain at most $MAX_FILES files" }
            val name = SkillDocumentFormat.validate(decode(bundle.getValue(ENTRY)))
            require(name !in bundles) { "Another folder in this import is also named $name" }
            bundles[name] = bundle
        } catch (invalid: Exception) {
            if (invalid is kotlinx.coroutines.CancellationException || folders.size == 1) throw invalid
            rejected += "${folder.trimEnd('/')}: ${invalid.message}"
        }
        check(bundles.isNotEmpty()) { rejected.joinToString("\n") }
        val (repository, prefix) = storage(scope)
        val taken = bundles.keys.filter { repository.exists("$prefix$it") }
        val selected = if (replace) bundles.keys.toList() else bundles.keys - taken.toSet()
        if (selected.isNotEmpty()) {
            beforePublish(selected.toList())
            publish(bundles.filterKeys { it in selected }, repository, prefix, stagingHome(scope))
        }
        return SkillImport(selected.map { SkillImport.Installed(stored(scope, it), bundles.getValue(it).size) },
            if (replace) emptyList() else taken, rejected)
    }

    /** Every file is staged outside discovery first, so the catalog never sees a half-imported skill. */
    private suspend fun publish(bundles: Map<String, Map<String, ByteArray>>, repository: FileRepository, prefix: String, home: String) {
        val stage = "$home/${UUID.randomUUID()}"
        val folder = repository.resolveChecked(stage)
        try {
            for ((name, bundle) in bundles) for ((relative, bytes) in bundle) {
                currentCoroutineContext().ensureActive()
                val file = File(folder, "new/$name/$relative").toPath()
                Files.createDirectories(file.parent)
                Files.write(file, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
            }
            for (name in bundles.keys) {
                val target = "$prefix$name"
                val previous = "$stage/previous/$name"
                val replaced = repository.exists(target)
                if (replaced) check(repository.move(target, previous)) { "The installed skill $name could not be replaced" }
                try { check(repository.move("$stage/new/$name", target)) { "Skill publication failed: $name" } }
                catch (failure: Throwable) {
                    if (replaced) withContext(NonCancellable) { if (!repository.exists(target)) repository.move(previous, target) }
                    throw failure
                }
                if (replaced) PathSecurity.deleteTreeNoFollow(File(folder, "previous/$name"))
            }
        } finally {
            // A replaced version that could not be put back stays in "previous"; empty folders go.
            PathSecurity.deleteTreeNoFollow(File(folder, "new"))
            File(folder, "previous").delete()
            folder.delete()
        }
    }

    private fun bundleReader(document: SkillDocument): SkillFiles {
        if (document.bundled) return requireNotNull(BundledAgentSkills.files(document.skill.name)) { "This built-in skill has no resource files; use its documented tools" }
        return SkillBundleReader(document.sourceRoot, document.bundleDirectory, document.validateSource)
    }

    /** Private folders outside discovery, on the same storage as the skills of [scope]. */
    private fun stagingHome(scope: String) = if (scope == "workspace") ".droide/skill-imports" else ".imports"

    private fun storage(scope: String): Pair<FileRepository, String> = when (scope) {
        "workspace" -> files to ".droide/skills/"
        "user" -> FileRepository(requireNotNull(personalRoot) { "Personal skill storage is unavailable" }) to ""
        else -> error("Skill scope must be workspace or user")
    }

    private fun stored(scope: String, name: String): SkillDocument {
        // A workspace override must not make saving a personal skill return that override's receipt.
        return requireNotNull(manager(scope).document(name)) { "Skill was saved but is not discoverable; inspect its frontmatter" }
    }

    companion object {
        private const val ENTRY = "SKILL.md"
        const val MAX_FILES = 1_000
        const val MAX_ENTRIES = 4_000
        const val MAX_RESOURCE_BYTES = 10_000_000
        const val MAX_IMPORT_BYTES = 32_000_000
        fun personalRoot(context: android.content.Context?): File? = context?.filesDir?.let { File(it, "agent-skills") }

        fun requireManagedName(name: String) {
            require(name.length in 1..64 && Regex("[a-z0-9]+(?:[-_][a-z0-9]+)*").matches(name)) { "Invalid managed skill name" }
        }

        /** A folder with SKILL.md is one skill including everything below it. Files outside such folders are ignored. */
        internal fun skillFolders(paths: Collection<String>): List<String> {
            val folders = paths.filter { it.substringAfterLast('/') == ENTRY }.map { it.removeSuffix(ENTRY) }.toSet()
            return folders.filter { folder -> folders.none { it != folder && folder.startsWith(it) } }
        }

        internal fun packagingLeftover(path: String): Boolean = path.split('/').any {
            it == ".git" || it == "node_modules" || it == "__MACOSX" || it == ".DS_Store" || it.startsWith("._")
        }

        internal fun resourcePath(path: String): String = safeRelative(path).also {
            require(!AgentWorkspacePathPolicy.internalArtifact(it)) { "Private repository state and temporary files are not skill resources" }
        }

        internal fun safeRelative(path: String): String {
            require(path.isNotEmpty() && path.length <= 500 && !path.startsWith('/') && '\\' !in path) { "Use a relative skill path" }
            path.split('/').forEach { PathSecurity.safeLeafName(it) }
            return path
        }

        internal fun boundedBytes(input: InputStream, limit: Int, name: String = "Skill file"): ByteArray {
            require(limit >= 0)
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8_192)
            while (true) {
                val read = input.read(buffer, 0, minOf(buffer.size, limit + 1 - out.size()))
                if (read == -1) break
                require(read > 0 && out.size() + read <= limit) { "$name exceeds the skill size limit or cannot be read" }
                out.write(buffer, 0, read)
            }
            return out.toByteArray()
        }

        private fun decode(bytes: ByteArray): String = try { Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        } catch (_: java.nio.charset.CharacterCodingException) { error("This file is not UTF-8 text") }
    }
}
