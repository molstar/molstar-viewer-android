package org.molstar.viewer

/**
 * Naming and identity rules for the native file transport.
 *
 * These decide what a provider-supplied file is called once it reaches Mol* and
 * which import batch may be deleted from the transport directory. They hold no
 * Android types so they can be covered by unit tests rather than by asserting on
 * source text.
 */
object NativeFileTransport {
    private val CONTROL_CHARACTERS = Regex("[\\u0000-\\u001f\\u007f]")
    private val BATCH_ID = Regex(
        "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$",
    )

    /**
     * Reduce a display name to one path segment that is safe to hand to Mol* as a
     * browser file name. Meaningful extensions, including inner ones such as
     * `.pdb.gz`, are preserved because Mol* selects its parser from them.
     */
    fun normalizeDisplayName(name: String?, index: Int, uriSegment: String? = null): String {
        val display = cleanLeaf(name)
        val uriName = cleanLeaf(uriSegment)
        // Some providers return a label or document ID but expose the filename in the URI.
        if (!hasFormatSuffix(display) && hasFormatSuffix(uriName)) {
            if (!display.endsWith(".gz", true) || uriName.endsWith(".gz", true)) return uriName
        }
        return display.ifBlank { uriName }.ifBlank { "file-${index + 1}" }
    }

    private fun cleanLeaf(value: String?): String = value.orEmpty()
        .substringAfterLast('/').substringAfterLast('\\')
        .replace(CONTROL_CHARACTERS, "_").trim()
        .takeUnless { it == "." || it == ".." }.orEmpty()

    private fun hasFormatSuffix(name: String): Boolean {
        val stem = if (name.endsWith(".gz", ignoreCase = true)) name.dropLast(3) else name
        return when (stem.substringAfterLast('.', "").lowercase()) {
            "", "bin", "txt" -> false
            else -> true
        }
    }

    /** A share's type describes the whole selection and can be a wildcard. */
    fun resolveMimeType(providerType: String?, singleFileType: String?): String {
        val provider = concreteType(providerType)
        val sender = concreteType(singleFileType)
        return when {
            provider.isEmpty() -> sender
            sender.isEmpty() || sender == "application/octet-stream" -> provider
            provider == "application/octet-stream" || provider == "text/plain" -> sender
            else -> provider
        }
    }

    private fun concreteType(value: String?): String = value.orEmpty()
        .substringBefore(';').trim().lowercase()
        .takeIf { '/' in it && '*' !in it }.orEmpty()

    // Android's picker cannot express a union of MIME types and filename extensions.
    fun pickerMimeTypes(acceptTypes: List<String>): List<String> {
        val types = acceptTypes.flatMap { it.split(',') }.map { it.trim() }.filter { it.isNotEmpty() }
        if (types.any { '/' !in it || it.startsWith('.') || it == "*/*" }) return emptyList()
        return types.distinct()
    }

    /**
     * Only an identifier this application generated may name a directory that is
     * deleted recursively, so a value arriving from the WebView is accepted only
     * when it is exactly a UUID.
     */
    fun isBatchId(value: String): Boolean = BATCH_ID.matches(value)
}
