package com.baystudio.droide.core

import java.io.File

/** Optional client defaults; existing files and the user's SSH configuration remain authoritative. */
internal object UbuntuSshClientDefaults {
    const val CONFIG = "etc/ssh/ssh_config.d/90-droide-client.conf"
    const val CONTENT = "# Droide client defaults; override per host in ~/.ssh/config or with -o.\n" +
        "# Only connection setup is timed; an established session has no time limit.\n" +
        "Match final\n    ConnectTimeout 15\n    IPQoS none\nMatch all\n"

    fun install(rootfs: File): Boolean = UbuntuGuestDefaultFile.install(rootfs, CONFIG, CONTENT)
}
