package com.baystudio.droide.core

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** The files of one skill, from a folder on disk or from the app itself. */
internal interface SkillFiles {
    fun isDirectory(relative: String): Boolean
    suspend fun paths(folder: String = ""): List<String>
    suspend fun read(relative: String, limit: Int): ByteArray
}

/** Bounded, no-follow reads. Reject replaced parents/files before returning any resource bytes. */
internal class SkillBundleReader(root: File, directory: File, private val validateSource: () -> Unit = {}) : SkillFiles {
    private val anchor = root.toPath().toAbsolutePath().normalize()
    private val base = directory.toPath().toAbsolutePath().normalize()
    private val originalParents = parents(base)
    private data class Version(val key: Any, val bytes: Long, val modified: FileTime, val created: FileTime)

    private fun parents(directory: Path): List<Any> {
        require(directory.startsWith(anchor)) { "Skill resources escape their source" }
        var current = anchor
        val keys = mutableListOf<Any>()
        for (part in listOf("") + anchor.relativize(directory).map { it.toString() }.filter { it.isNotEmpty() }) {
            if (part.isNotEmpty()) current = current.resolve(part)
            val attrs = Files.readAttributes(current, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            require(attrs.isDirectory) { "Skill resource parent is not an ordinary directory" }
            keys += checkNotNull(attrs.fileKey())
        }
        return keys
    }

    private fun checkBase() {
        validateSource()
        check(parents(base) == originalParents) { "Skill folder changed; refresh before reading resources" }
    }

    override fun isDirectory(relative: String): Boolean =
        Files.isDirectory(base.resolve(SkillManagement.resourcePath(relative)), NOFOLLOW_LINKS)

    override suspend fun paths(folder: String): List<String> = scan(folder, SkillManagement.MAX_FILES, null)

    /** Lists the ordinary files below [folder]. An import passes [onLink] to leave symbolic links out by name. */
    suspend fun scan(folder: String, maxFiles: Int, onLink: ((String) -> Unit)?): List<String> {
        checkBase()
        val result = mutableListOf<String>()
        var entries = 0
        var inspected = 0
        suspend fun visit(directory: Path, depth: Int) {
            currentCoroutineContext().ensureActive()
            require(depth <= 16) { "Skill resource nesting exceeds its limit" }
            val before = parents(directory)
            Files.newDirectoryStream(directory).use { children ->
                for (child in children) {
                    currentCoroutineContext().ensureActive()
                    require(++inspected <= maxFiles * 4) { "Skill directory contains too many entries" }
                    val relative = base.relativize(child).joinToString("/")
                    if (AgentWorkspacePathPolicy.internalArtifact(relative) || SkillManagement.packagingLeftover(relative)) continue
                    require(++entries <= maxFiles * 2) { "Skill resources exceed their entry limit" }
                    val attrs = Files.readAttributes(child, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                    if (attrs.isDirectory) visit(child, depth + 1)
                    else if (attrs.isSymbolicLink && onLink != null) onLink(relative)
                    else {
                        require(attrs.isRegularFile && result.size < maxFiles) { "Skill contains unsupported resources or symbolic links" }
                        result += SkillManagement.resourcePath(relative)
                    }
                }
            }
            check(parents(directory) == before) { "Skill resource directory changed during listing" }
        }
        visit(if (folder.isEmpty()) base else base.resolve(SkillManagement.resourcePath(folder)), 0)
        checkBase()
        return result.sorted()
    }

    override suspend fun read(relative: String, limit: Int): ByteArray {
        currentCoroutineContext().ensureActive()
        checkBase()
        val path = base.resolve(SkillManagement.resourcePath(relative))
        val beforeParents = parents(path.parent)
        fun version(): Version {
            val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            require(attrs.isRegularFile && attrs.size() in 0..limit.toLong()) { "Skill resource is not a bounded ordinary file" }
            return Version(checkNotNull(attrs.fileKey()), attrs.size(), attrs.lastModifiedTime(), attrs.creationTime())
        }
        val before = version()
        val bytes = Files.newInputStream(path, NOFOLLOW_LINKS).use { SkillManagement.boundedBytes(it, limit, relative) }
        currentCoroutineContext().ensureActive()
        check(version() == before && parents(path.parent) == beforeParents) { "Skill resource changed during read" }
        checkBase()
        return bytes
    }
}
