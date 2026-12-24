package app.parley.update

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.PackageManager.PackageInfoFlags
import android.os.Build
import app.parley.core.UpdateProblem
import java.io.File

/** Says why [File] must not be installed over this app, or null when it may. */
internal fun interface ApkCheck { fun problem(apk: File): UpdateProblem? }

/** The app as it is installed now. */
internal class InstalledApp(
    private val context: Context,
    private val packages: PackageManager = context.packageManager,
    private val readApk: (File) -> PackageInfo? = { packages.getPackageArchiveInfo(it.path, SIGNED) },
) : ApkCheck {
    private val me = packages.getPackageInfo(context.packageName, SIGNED)

    /** Only this number says which version is newer. Names are for people. */
    val versionCode: Long = me.longVersionCode

    /** A store updates its own installs, and a debug build has another signature than the releases. */
    fun mayUpdateItself(): Boolean {
        if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) return false
        val source = packages.getInstallSourceInfo(context.packageName)
        return source.packageSource != PackageInstaller.PACKAGE_SOURCE_STORE && source.installingPackageName !in STORES
    }

    /** Android checks the signature again when installing. Doing it here too means a wrong file is never offered. */
    override fun problem(apk: File): UpdateProblem? {
        val new = readApk(apk) ?: return UpdateProblem.NOT_VERIFIED
        val signers = signersOf(new)
        return when {
            new.packageName != me.packageName || new.longVersionCode <= versionCode -> UpdateProblem.NOT_VERIFIED
            signers.isEmpty() || signers != signersOf(me) -> UpdateProblem.NOT_VERIFIED
            (new.applicationInfo?.minSdkVersion ?: 0) > Build.VERSION.SDK_INT -> UpdateProblem.NEEDS_NEWER_ANDROID
            else -> null
        }
    }

    private fun signersOf(info: PackageInfo) = info.signingInfo?.apkContentsSigners.orEmpty().toSet()

    private companion object {
        val SIGNED: PackageInfoFlags = PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
        /** Stores that may not mark their installs as coming from a store. */
        val STORES = setOf(
            "com.android.vending", "org.fdroid.fdroid", "com.sec.android.app.samsungapps", "com.huawei.appmarket",
            "com.xiaomi.mipicks", "com.amazon.venezia",
        )
    }
}
