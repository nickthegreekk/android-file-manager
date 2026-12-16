package com.nikosm.filemanager.data

import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.fs.LocalFs
import com.nikosm.filemanager.fs.writeAllBytes
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChecksumsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `sha256 and md5 of hello match the known digests`(): Unit = runBlocking {
        val fs = LocalFs(tmp.newFolder().toPath())
        fs.writeAllBytes(FsPath.of("hello.txt"), "hello".toByteArray())

        val (sha, md5) = Checksums.of(fs, FsPath.of("hello.txt"))

        assertEquals("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824", sha)
        assertEquals("5d41402abc4b2a76b9719d911017c592", md5)
    }

    @Test
    fun `empty file hashes to the well-known empty digests`(): Unit = runBlocking {
        val fs = LocalFs(tmp.newFolder().toPath())
        fs.writeAllBytes(FsPath.of("empty"), ByteArray(0))

        val (sha, md5) = Checksums.of(fs, FsPath.of("empty"))

        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", sha)
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", md5)
    }
}
