package com.nikosm.filemanager.fs

/**
 * A path relative to the root of one [Fs] backend.
 *
 * Deliberately not a [java.io.File] and not a String. A local disk, a SAF tree and an SMB share
 * disagree about separators and about which names are legal, and a path rebuilt from user-supplied
 * text is how `..` traversal arrives. Invariants: a segment is never empty, never "." or "..", and
 * never contains '/'. A '\' *is* allowed (it is a legal byte in a Linux and in an NTFS name) and
 * backends that cannot represent it reject it themselves — SMB, whose separator it is, does.
 */
data class FsPath(val segments: List<String>) {

    init {
        require(segments.none { it.isEmpty() || it == "." || it == ".." || '/' in it }) {
            "illegal path segment: $segments"
        }
    }

    val isRoot: Boolean get() = segments.isEmpty()

    /** The last segment, or "" at the root. */
    val name: String get() = segments.lastOrNull() ?: ""

    val parent: FsPath? get() = if (isRoot) null else FsPath(segments.dropLast(1))

    fun child(name: String): FsPath = resolve(name)

    /**
     * Appends [relative], accepting '/' or '\' as separators, and resolving "." and ".." against
     * what is already there. Throws [IllegalArgumentException] if it would climb above the root.
     */
    fun resolve(relative: String): FsPath {
        var out = segments
        for (part in relative.split('/', '\\')) {
            when {
                part.isEmpty() || part == "." -> Unit
                part == ".." -> {
                    require(out.isNotEmpty()) { "path escapes the filesystem root: $relative" }
                    out = out.dropLast(1)
                }
                else -> out = out + part
            }
        }
        return FsPath(out)
    }

    /** This path placed under [parent]: [parent]'s segments followed by ours. */
    fun under(parent: FsPath): FsPath = FsPath(parent.segments + segments)

    /** This path relative to [ancestor], or null when it is not inside it. */
    fun relativeTo(ancestor: FsPath): FsPath? {
        if (segments.size < ancestor.segments.size) return null
        if (segments.subList(0, ancestor.segments.size) != ancestor.segments) return null
        return FsPath(segments.drop(ancestor.segments.size))
    }

    override fun toString(): String = "/" + segments.joinToString("/")

    companion object {
        val Root = FsPath(emptyList())

        fun of(path: String): FsPath = Root.resolve(path)
    }
}
