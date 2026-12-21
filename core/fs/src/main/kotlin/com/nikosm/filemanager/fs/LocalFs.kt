package com.nikosm.filemanager.fs

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.AccessDeniedException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

/**
 * A real directory on this machine, addressed through [FsPath].
 *
 * Used for the app's own directories (cache, staging area for downloads) and, with
 * MANAGE_EXTERNAL_STORAGE, for the shared storage tree.
 */
/**
 * A filesystem on the JVM's local disk, rooted at [root]. [rootEntries], when set, replaces the
 * directory listing of the root itself with a fixed set of child names (each still read from the
 * real [root]): Android's SELinux policy denies an app the listing of "/", while individual
 * top-level directories such as /system and /vendor are readable, so the root can still show them.
 */
class LocalFs(private val root: Path, private val rootEntries: List<String>? = null) : Fs {

    override val scheme: String = "file"

    init {
        require(Files.isDirectory(root)) { "not a directory: $root" }
    }

    private fun path(path: FsPath): Path = root.resolve(path.segments.joinToString("/"))

    private suspend fun <T> io(on: FsPath, block: () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: NoSuchFileException) {
            throw FsException.NotFound(on, e)
        } catch (e: AccessDeniedException) {
            throw FsException.AccessDenied(on, e)
        } catch (e: IOException) {
            throw FsException.Other(on, e)
        }
    }

    private fun stat(of: FsPath, attributes: BasicFileAttributes) = FsStat(
        path = of,
        isDirectory = attributes.isDirectory,
        size = attributes.size(),
        mtimeMillis = attributes.lastModifiedTime().toMillis(),
        fileId = attributes.fileKey()?.toString(),
    )

    override suspend fun stat(path: FsPath): FsStat = io(path) {
        stat(path, Files.readAttributes(path(path), BasicFileAttributes::class.java))
    }

    override suspend fun list(path: FsPath): List<FsStat> = io(path) {
        if (path.isRoot && rootEntries != null) {
            return@io rootEntries.mapNotNull { name ->
                val attrs = try {
                    Files.readAttributes(root.resolve(name), BasicFileAttributes::class.java)
                } catch (e: java.io.IOException) {
                    null
                } ?: return@mapNotNull null
                stat(path.child(name), attrs)
            }.sortedWith(compareBy({ !it.isDirectory }, { it.path.name.lowercase() }))
        }
        Files.newDirectoryStream(path(path)).use { stream ->
            stream.mapNotNull { child ->
                val attrs = try {
                    Files.readAttributes(child, BasicFileAttributes::class.java)
                } catch (e: java.io.IOException) {
                    // A dangling symlink (or an entry that vanished meanwhile) must not fail the
                    // whole listing: skip it.
                    null
                } ?: return@mapNotNull null
                stat(path.child(child.fileName.toString()), attrs)
            }.sortedWith(compareBy({ !it.isDirectory }, { it.path.name.lowercase() }))
        }
    }

    override suspend fun openRead(path: FsPath, offset: Long): InputStream = io(path) {
        val stream = Files.newInputStream(path(path))
        var left = offset
        while (left > 0) {
            val skipped = stream.skip(left)
            if (skipped <= 0) break
            left -= skipped
        }
        stream
    }

    override suspend fun openWrite(path: FsPath, mode: WriteMode): OutputStream = io(path) {
        val target = path(path)
        target.parent?.let { Files.createDirectories(it) }
        when (mode) {
            WriteMode.Truncate -> Files.newOutputStream(
                target,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE,
            )

            WriteMode.Append -> Files.newOutputStream(
                target,
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND,
                StandardOpenOption.WRITE,
            )

            is WriteMode.Resume -> {
                if (!Files.exists(target)) throw FsException.NotFound(path)
                val channel = FileChannel.open(target, StandardOpenOption.WRITE)
                val size = channel.size()
                if (size < mode.offset) {
                    channel.close()
                    throw FsException.Other(
                        path,
                        IOException("cannot resume at ${mode.offset}: the file is only $size bytes"),
                    )
                }
                channel.position(mode.offset)
                Channels.newOutputStream(channel)
            }
        }
    }

    override suspend fun createDirectory(path: FsPath): Unit = io(path) {
        Files.createDirectories(path(path))
    }

    override suspend fun delete(path: FsPath, recursive: Boolean): Unit = io(path) {
        val target = path(path)
        if (!recursive) {
            Files.delete(target)
        } else {
            Files.walkFileTree(target, object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.delete(file)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                    Files.delete(dir)
                    return FileVisitResult.CONTINUE
                }
            })
        }
    }

    override suspend fun rename(from: FsPath, to: FsPath, replace: Boolean): Unit = io(from) {
        val target = path(to)
        target.parent?.let { Files.createDirectories(it) }
        // ATOMIC_MOVE alone is rename(2) on Linux and *replaces* an existing target silently, so
        // it is only requested together with REPLACE_EXISTING. Without replace, no options at all:
        // the unix implementation then throws FileAlreadyExistsException instead of clobbering.
        val options = if (replace) {
            arrayOf<StandardCopyOption>(StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } else {
            emptyArray<StandardCopyOption>()
        }
        Files.move(path(from), target, *options)
    }

    override suspend fun setMtime(path: FsPath, mtimeMillis: Long): Unit = io(path) {
        Files.setLastModifiedTime(path(path), FileTime.fromMillis(mtimeMillis))
    }
}
