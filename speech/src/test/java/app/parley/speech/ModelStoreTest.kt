package app.parley.speech

import app.parley.core.ModelFile
import app.parley.core.ModelState
import app.parley.speech.models.ModelStore
import app.parley.speech.work.sha256
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class ModelStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = MockWebServer()
    private val one = ByteArray(300_000) { (it * 7).toByte() }
    private val two = ByteArray(5_000) { (it * 3).toByte() }
    private var damaged = 0

    @Before fun start() = server.start()
    @After fun stop() = server.close()

    private fun file(name: String, bytes: ByteArray) = ModelFile(name, server.url("/$name").toString(), bytes.size.toLong(), sha256(bytes))
    private val dir get() = File(folder.root, "models")
    private fun store(space: Long = Long.MAX_VALUE) =
        ModelStore(dir, OkHttpClient(), listOf(file("one", one), file("two", two)), { space }, { damaged++ })

    private fun respond(bytes: ByteArray, code: Int = 200) = server.enqueue(MockResponse.Builder().code(code).body(Buffer().write(bytes)).build())

    @Test fun downloadsEverythingAndIsReadyNextTime() = runBlocking {
        respond(one); respond(two)
        val store = store()
        assertEquals(ModelState.Missing, store.state.value)
        assertTrue(store.download())
        assertEquals(ModelState.Ready, store.state.value)
        assertArrayEquals(one, File(dir, "one").readBytes())
        assertEquals(ModelState.Ready, store().state.value)
        assertTrue(store().verify())
    }

    @Test fun continuesWhereItStopped() = runBlocking {
        dir.mkdirs()
        File(dir, "one.part").writeBytes(one.copyOf(100_000))
        respond(one.copyOfRange(100_000, one.size), 206); respond(two)
        assertTrue(store().download())
        assertEquals("bytes=100000-", server.takeRequest().headers["Range"])
        assertArrayEquals(one, File(dir, "one").readBytes())
    }

    @Test fun startsAgainWhenTheServerCannotResume() = runBlocking {
        dir.mkdirs()
        File(dir, "one.part").writeBytes(one.copyOf(100_000))
        respond(one); respond(two)
        assertTrue(store().download())
        assertArrayEquals(one, File(dir, "one").readBytes())
    }

    @Test fun brokenConnectionKeepsThePartForLater() {
        server.enqueue(MockResponse.Builder().body(Buffer().write(one)).onResponseBody(SocketEffect.ShutdownConnection).build())
        val store = store()
        assertThrows(IOException::class.java) { runBlocking { store.download() } }
        assertTrue(store.state.value is ModelState.Downloading)
        assertFalse(File(dir, "one").exists())
        val had = File(dir, "one.part").length()
        assertTrue(had in 1 until one.size)

        respond(one.copyOfRange(had.toInt(), one.size), 206); respond(two)
        runBlocking { assertTrue(store().download()) }
        assertArrayEquals(one, File(dir, "one").readBytes())
    }

    @Test fun damagedDownloadIsRepeatedOnce() = runBlocking {
        respond(ByteArray(one.size)); respond(one); respond(two)
        assertTrue(store().download())
        assertArrayEquals(one, File(dir, "one").readBytes())
    }

    @Test fun wrongFileFailsClearly() = runBlocking {
        respond(ByteArray(one.size)); respond(ByteArray(one.size))
        val store = store()
        assertFalse(store.download())
        assertEquals(ModelState.Failed(ModelStore.BAD_CHECKSUM), store.state.value)
        assertFalse(File(dir, "one").exists())
        assertFalse(File(dir, "one.part").exists())
    }

    @Test fun missingFileAndFullStorageFailClearly() = runBlocking {
        respond(ByteArray(0), 404)
        val store = store()
        assertFalse(store.download())
        assertEquals(ModelState.Failed("http 404"), store.state.value)
        val full = store(space = 1000)
        assertFalse(full.download())
        assertEquals(ModelState.Failed(ModelStore.NO_SPACE), full.state.value)
    }

    @Test fun corruptedFileIsFoundAndFetchedAgain() = runBlocking {
        respond(one); respond(two)
        store().download()
        File(dir, "one").writeBytes(ByteArray(one.size))
        val store = store()
        assertEquals(ModelState.Ready, store.state.value)
        assertFalse(store.verify())
        assertEquals(1, damaged)
        assertEquals(ModelState.Missing, store.state.value)
        respond(one)
        assertTrue(store.download())
        assertEquals(3, server.requestCount)
        assertTrue(store.verify())
    }

    @Test fun anotherChoiceKeepsWhatIsNeededAndDeletesOnlyWhatIsNot() = runBlocking {
        respond(one); respond(two)
        val store = store()
        store.download()
        val more = file("three/model", two)
        store.choose(listOf(file("one", one), more), unwanted = listOf(file("two", two)))
        assertEquals(ModelState.Missing, store.state.value)
        assertEquals(one.size.toLong(), store.bytesOnPhone.value)
        assertFalse(File(dir, "two").exists())
        assertFalse(store.verify())
        respond(two)
        assertTrue(store.download())
        assertEquals("nothing twice", 3, server.requestCount)
        assertTrue(store.verify())
        store.choose(listOf(file("one", one)), unwanted = listOf(more))
        assertEquals(ModelState.Ready, store.state.value)
        assertEquals(listOf("one"), dir.list()!!.toList())
    }

    @Test fun deleteRemovesEverything() = runBlocking {
        respond(one); respond(two)
        val store = store()
        store.download()
        store.delete()
        assertEquals(ModelState.Missing, store.state.value)
        assertFalse(dir.exists())
    }
}
