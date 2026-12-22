package com.baystudio.droide.core

 
object SensitivePathPolicy {
    /** What agents, language servers and shared projects must not see without asking. */
    fun isSensitive(path: String): Boolean = isSecret(path) || segments(path).lastOrNull() in SHARED_PROJECT_FILES

    /** What the user's own Source Control and search leave out. Project files that belong in Git are not secrets. */
    fun isSecret(path: String): Boolean {
        val segments = segments(path)
        val base = segments.lastOrNull().orEmpty()

        // Monorepos, submodules and nested worktrees must receive the same protection as workspace-root metadata.

        if (segments.any { it == ".droide" || it == ".git" }) return true
        if (base in SHARED_PROJECT_FILES) return false
        if (base == ".env" || base.startsWith(".env.")) return true
        if (base in EXACT_SECRET_FILES) return true
        if (base in PRIVATE_KEY_NAMES) return true
        if (SECRET_EXTENSIONS.any(base::endsWith)) return true
        return false
    }

    private fun segments(path: String) = path.replace('\\', '/').lowercase().trim().split('/').filter { it.isNotEmpty() && it != "." }

    private val SHARED_PROJECT_FILES =
        setOf("gradle.properties", ".env.example", ".env.sample", ".env.template", ".env.dist")

    private val EXACT_SECRET_FILES = setOf(
        ".npmrc",
        ".pypirc",
        ".git-credentials",
        "local.properties",
        "secrets.properties",
        "keystore.properties",
        "credentials.json",
        "service-account.json",
        "service_account.json",
    )

    private val PRIVATE_KEY_NAMES = setOf("id_rsa", "id_dsa", "id_ecdsa", "id_ed25519")
    private val SECRET_EXTENSIONS = listOf(".pem", ".key", ".p12", ".pfx", ".jks", ".keystore")
}
