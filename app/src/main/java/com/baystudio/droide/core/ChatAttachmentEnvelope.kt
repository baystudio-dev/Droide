package com.baystudio.droide.core

/** Text format saved by the chat composer, including conversations created before ACP projection. */
internal object ChatAttachmentEnvelope {
    const val MARKER = "\n\n[Attached context]\n"
    const val TRUNCATED = "[Text excerpt is incomplete; use read_file with this path and next_offset to read the rest.]\n"
    const val VIDEO = "[Video input consists of bounded sampled frames only. Audio and unsampled intervals were not analyzed.]\n"

    fun heading(name: String) = "\n--- $name ---\n"
    fun metadata(ref: ChatMediaRef) =
        "[Chat attachment: path=${ref.path}; type=${ref.mediaType}; bytes=${ref.bytes}; expires_at=${ref.expiresAt}]\n"

    fun placeholder(ref: ChatMediaRef): String {
        val kind = when {
            ref.mediaType.startsWith("image/") -> "Image"
            ref.mediaType.startsWith("video/") -> "Video"
            else -> "File"
        }
        return "[$kind attachment: ${ref.name}]"
    }
}
