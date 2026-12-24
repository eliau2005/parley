package app.parley.drive

import android.net.Uri
import app.parley.core.RemoteCopy
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
class DriveAudioAccessTest {
    @get:Rule val dir = TemporaryFolder()
    private lateinit var bench: Bench
    private lateinit var folder: File
    private lateinit var access: DriveAudioAccess
    private val audio = ByteArray(200_000) { (it / 3).toByte() }

    @Before fun setUp() {
        bench = Bench(dir.root)
        folder = File(dir.root, "cache/drive-audio")
        access = DriveAudioAccess(bench.client, bench.phone, folder)
    }
    @After fun tearDown() = bench.drive.server.close()

    private fun cloudOnly() = bench.backedUp("a.ogg", audio, 1).let { bench.recordings.row("a.ogg").copy(localUri = null) }

    @Test fun `plays from the phone when it can`() {
        val remote = RemoteCopy("Ab_1", null, 1, START)
        assertEquals("content://x", access.playbackUri(recording(local = "content://x", remote = remote)))
        assertEquals("parley-drive://Ab_1", access.playbackUri(recording(local = null, remote = remote)))
        assertNull(access.playbackUri(recording(local = null)))
    }

    @Test fun `decodes the local file in place`() = runBlocking {
        val r = bench.onPhone("a.ogg", audio, 1)
        assertEquals(r.localUri, access.openForDecoding(r))
        assertTrue(bench.drive.requests.isEmpty())
    }

    @Test fun `downloads, and cleans up when released`() = runBlocking {
        val uri = access.openForDecoding(cloudOnly())
        val file = File(Uri.parse(uri).path!!)
        assertArrayEquals(audio, file.readBytes())
        access.releaseTemp(uri)
        assertFalse(file.exists())
    }

    @Test fun `downloads when the local file has just gone`() = runBlocking {
        bench.backedUp("a.ogg", audio, 1)
        bench.phone.files.clear()
        assertTrue(access.openForDecoding(bench.recordings.row("a.ogg")).startsWith("file://"))
    }

    @Test fun `an address that now leads to another call is not decoded`() = runBlocking {
        bench.backedUp("a.ogg", audio, 1)
        val alone = bench.onPhone("b.ogg", audio, 2)
        bench.phone.files.replaceAll { _, _ -> ByteArray(10) }
        bench.phone.names.replaceAll { _, _ -> "other.ogg" }

        val copy = access.openForDecoding(bench.recordings.row("a.ogg"))
        assertArrayEquals(audio, File(Uri.parse(copy).path!!).readBytes())

        val e = assertThrows(IOException::class.java) { runBlocking { access.openForDecoding(alone) } }
        assertFalse(e.message!!.contains(".ogg"))
        bench.phone.names.clear() // MediaStore gives no name
        assertThrows(IOException::class.java) { runBlocking { access.openForDecoding(alone) } }
        Unit
    }

    @Test fun `a damaged download is an error and leaves nothing behind`() {
        val r = cloudOnly()
        bench.drive.files.single().md5 = "0".repeat(32)
        assertThrows(IOException::class.java) { runBlocking { access.openForDecoding(r) } }
        assertEquals(0, folder.listFiles()!!.size)
    }

    @Test fun `no audio anywhere is an error`() {
        assertThrows(IOException::class.java) { runBlocking { access.openForDecoding(recording(local = null)) } }
    }

    @Test fun `release deletes nothing outside its folder`() {
        folder.mkdirs()
        val outside = File(dir.root, "keep.ogg").apply { writeText("x") }
        val nested = File(folder, "sub").apply { mkdirs() }.resolve("keep.ogg").apply { writeText("x") }
        val link = File(folder, "link.ogg")
        Files.createSymbolicLink(link.toPath(), outside.toPath())
        listOf(
            "file://${outside.path}", "file://${folder.path}/../../keep.ogg", "file://${folder.path}/%2e%2e/%2E%2E/keep.ogg",
            "file://${folder.path}/..%2F..%2Fkeep.ogg", "file://${link.path}", "file://${nested.path}", "file://${folder.path}",
            outside.path, "content://media/external/audio/media/1", "file://", "",
        ).forEach(access::releaseTemp)
        assertTrue(outside.exists() && nested.exists() && link.exists() && folder.exists())
    }

    @Test fun `abandoned copies are dropped by the next download`() = runBlocking {
        folder.mkdirs()
        val old = File(folder, "old.ogg").apply { writeText("x"); setLastModified(0) }
        access.openForDecoding(cloudOnly())
        assertFalse(old.exists())
    }
}
