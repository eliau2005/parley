package app.parley.data

import app.parley.core.ScanResult
import app.parley.core.Settings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DataModuleTest {
    @Test fun `works on a phone that granted nothing`() = runTest {
        val module = DataModule(context())
        assertEquals(ScanResult(emptyList(), 0), module.recordings.scan())
        assertEquals(0, module.recordings.library().first().size)
        assertEquals(null, module.transcripts.get("x"))
        assertEquals(Settings(), module.settings.current())
    }
}
