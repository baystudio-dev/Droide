package com.baystudio.droide.core

import java.io.File

/** Optional system-level Git defaults; user and repository settings take precedence. */
internal object UbuntuGitDefaults {
    const val CONFIG = "etc/gitconfig"
    // Android refuses hard links and PRoot keeps their contents in the guest, so linked objects leave the project.
    const val CONTENT = "# Droide: keep Git objects inside the repository. Android has no hard links.\n" +
        "# Override with: git config --global core.createObject link\n" +
        "[core]\n\tcreateObject = rename\n"

    fun install(rootfs: File): Boolean = UbuntuGuestDefaultFile.install(rootfs, CONFIG, CONTENT)
}
