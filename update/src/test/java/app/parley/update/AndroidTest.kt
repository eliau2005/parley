package app.parley.update

import android.app.Application
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.Handler
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import app.parley.core.UpdateProblem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow
import java.io.File

/** What only Android can answer: who signed a file, who installed the app, and the installer itself. */
@RunWith(RobolectricTestRunner::class)
class AndroidTest {
    @get:Rule val folder = TemporaryFolder()
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val packages = shadowOf(app.packageManager)
    private val apk by lazy { File(folder.root, "new.apk").apply { writeText("abc") } }

    private fun info(code: Long, signer: String, name: String = app.packageName, minSdk: Int = 33) = PackageInfo().apply {
        packageName = name
        longVersionCode = code
        signingInfo = Shadow.newInstanceOf(SigningInfo::class.java).also { shadowOf(it).setSignatures(arrayOf(Signature(signer))) }
        applicationInfo = ApplicationInfo().also { it.packageName = name; it.minSdkVersion = minSdk }
    }

    @Before fun setUp() {
        app.applicationInfo.flags = app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE.inv()
        packages.installPackage(info(1_000, "aa"))
        packages.setInstallSourceInfo(app.packageName, null, null)
    }

    private fun problem(info: PackageInfo?) = InstalledApp(app, readApk = { info }).problem(File("new.apk"))

    @Test fun `accepts only a newer Parley with the same signature`() {
        assertEquals("not an APK", UpdateProblem.NOT_VERIFIED, InstalledApp(app).problem(apk))
        assertEquals(UpdateProblem.NOT_VERIFIED, problem(null))
        assertNull(problem(info(1_001, "aa")))
        assertEquals("other signature", UpdateProblem.NOT_VERIFIED, problem(info(1_001, "bb")))
        assertEquals("other app", UpdateProblem.NOT_VERIFIED, problem(info(1_001, "aa", name = "com.example")))
        assertEquals("same version", UpdateProblem.NOT_VERIFIED, problem(info(1_000, "aa")))
        assertEquals("older", UpdateProblem.NOT_VERIFIED, problem(info(2, "aa")))
        assertEquals(UpdateProblem.NEEDS_NEWER_ANDROID, problem(info(1_001, "aa", minSdk = 99)))
    }

    @Test fun `updates itself unless a store or a debugger installed it`() {
        val installed = InstalledApp(app)
        assertTrue(installed.mayUpdateItself())
        packages.setInstallSourceInfo(app.packageName, "com.android.vending", "com.android.vending")
        assertFalse(installed.mayUpdateItself())
        packages.setInstallSourceInfo(app.packageName, app.packageName, app.packageName)
        assertTrue(installed.mayUpdateItself())
        app.applicationInfo.flags = app.applicationInfo.flags or ApplicationInfo.FLAG_DEBUGGABLE
        assertFalse(installed.mayUpdateItself())
    }

    @Test fun `shows the switch for installing apps while it is off`() {
        packages.setCanRequestPackageInstalls(false)
        val screen = SessionInstaller(app).permissionScreen()
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, screen?.action)
        assertEquals("package:${app.packageName}", screen?.dataString)
        packages.setCanRequestPackageInstalls(true)
        assertNull(SessionInstaller(app).permissionScreen())
    }

    private fun report(session: Int, status: Int, question: Intent? = null) {
        app.sendBroadcast(
            Intent("${app.packageName}.UPDATE_STATUS").setPackage(app.packageName)
                .putExtra(PackageInstaller.EXTRA_SESSION_ID, session).putExtra(PackageInstaller.EXTRA_STATUS, status)
                .putExtra(Intent.EXTRA_INTENT, question),
        )
        shadowOf(app.mainLooper).idle()
    }

    /** Runs [begin], and answers for Android once the file was handed over. */
    private fun begin(status: Int, question: Intent?, onFailure: () -> Unit): Pair<Int, Intent?> = runBlocking {
        val installer = app.packageManager.packageInstaller
        val handedOver = CompletableDeferred<Int>()
        val callback = object : PackageInstaller.SessionCallback() {
            override fun onCreated(id: Int) = Unit
            override fun onBadgingChanged(id: Int) = Unit
            override fun onActiveChanged(id: Int, active: Boolean) = Unit
            override fun onProgressChanged(id: Int, progress: Float) = Unit
            // The test's Android calls a session finished as soon as it is committed. One that was given up is no success.
            override fun onFinished(id: Int, success: Boolean) { if (success) handedOver.complete(id) }
        }
        installer.registerSessionCallback(callback, Handler(app.mainLooper))
        val result = async(Dispatchers.IO) { SessionInstaller(app).begin(apk, onFailure) }
        val session = withTimeout(30_000) {
            while (!handedOver.isCompleted) {
                shadowOf(app.mainLooper).idle()
                delay(10)
            }
            handedOver.await()
        }
        installer.unregisterSessionCallback(callback)
        report(session, status, question)
        session to result.await()
    }

    @Test fun `passes on Android's question, and only a real failure is reported`() {
        var failures = 0
        val (first, question) = begin(PackageInstaller.STATUS_PENDING_USER_ACTION, Intent("ask")) { failures++ }
        assertEquals("ask", question?.action)
        report(first, PackageInstaller.STATUS_FAILURE_ABORTED)
        assertEquals("the user said no", 0, failures)
        val (second, _) = begin(PackageInstaller.STATUS_PENDING_USER_ACTION, Intent("ask")) { failures++ }
        report(second, PackageInstaller.STATUS_FAILURE_CONFLICT)
        assertEquals(1, failures)
    }

    @Test fun `a refusal before the question gives none`() {
        assertNull(begin(PackageInstaller.STATUS_FAILURE_INVALID, null) {}.second)
    }
}
