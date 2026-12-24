package app.parley.drive

import android.net.Uri
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSourceUtil
import androidx.media3.datasource.DataSpec
import app.parley.core.BackupProblem
import mockwebserver3.MockResponse
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DriveDataSourceTest {
    @get:Rule val dir = TemporaryFolder()
    private lateinit var bench: Bench
    private lateinit var source: DriveDataSource
    private val audio = ByteArray(100_000) { (it / 5).toByte() }
    private val uri = Uri.parse("parley-drive://Ab-C_1")

    @Before fun setUp() {
        bench = Bench(dir.root, authorizer = FakeAuthorizer("token-1", "token-2"))
        bench.drive.add("Ab-C_1", audio, emptyMap())
        source = DriveDataSource(bench.client)
    }
    @After fun tearDown() { source.close(); bench.drive.server.close() }

    private fun spec(position: Long = 0, length: Long = -1) = DataSpec(uri, position, length)

    @Test fun `streams the whole file`() {
        assertEquals(100_000L, source.open(spec()))
        assertArrayEquals(audio, DataSourceUtil.readToEnd(source))
    }

    @Test fun `seeks`() {
        assertEquals(40_000L, source.open(spec(60_000)))
        assertArrayEquals(audio.copyOfRange(60_000, 100_000), DataSourceUtil.readToEnd(source))
    }

    @Test fun `reads a bounded part`() {
        assertEquals(500L, source.open(spec(1000, 500)))
        assertArrayEquals(audio.copyOfRange(1000, 1500), DataSourceUtil.readToEnd(source))
    }

    @Test fun `copes with a server that ignores the range`() {
        bench.drive.intercept = { MockResponse.Builder().body(Buffer().write(audio)).build() }
        assertEquals(500L, source.open(spec(1000, 500)))
        assertArrayEquals(audio.copyOfRange(1000, 1500), DataSourceUtil.readToEnd(source))
    }

    @Test fun `renews a refused token once`() {
        bench.drive.validToken = "token-2"
        assertEquals(100_000L, source.open(spec()))
        source.close()
        bench.drive.validToken = "none"
        assertEquals(BackupProblem.NEEDS_SIGN_IN, assertThrows(DriveException::class.java) { source.open(spec()) }.problem)
    }

    @Test fun `past the end is said to the player`() {
        val e = assertThrows(DataSourceException::class.java) { source.open(spec(200_000)) }
        assertEquals(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, e.reason)
    }
}
