package com.baystudio.droide.core

import java.io.File
import org.eclipse.jgit.treewalk.FileTreeIterator
import org.eclipse.jgit.treewalk.WorkingTreeIterator
import org.eclipse.jgit.util.FS
import org.eclipse.jgit.util.FS_POSIX

/** Git records only files, links and directories. JGit lists pipes, sockets and devices as files too,
 * and opening a pipe nobody writes to never returns. */
internal class WorkspaceGitFileSystem private constructor(source: FS) : FS_POSIX(source) {
    override fun newInstance(): FS = WorkspaceGitFileSystem(this)

    override fun list(directory: File, strategy: FileTreeIterator.FileModeStrategy): Array<WorkingTreeIterator.Entry> =
        directory.listFiles().orEmpty().mapNotNull { file ->
            getAttributes(file).takeIf { it.isRegularFile || it.isDirectory || it.isSymbolicLink }
                ?.let { FileTreeIterator.FileEntry(file, this, it, strategy) }
        }.toTypedArray()

    companion object { val instance: FS by lazy { WorkspaceGitFileSystem(DETECTED) } }
}
