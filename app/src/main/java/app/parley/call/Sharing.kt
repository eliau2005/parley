package app.parley.call

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PersistableBundle
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.net.toUri

/** Android 13 and later confirm a copy themselves, and hide the preview of text marked as sensitive. */
fun Context.copyText(text: String) {
    val clip = ClipData.newPlainText(null, text)
    clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}

fun Context.shareText(text: String) =
    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))

fun Context.shareAudio(localUri: String) {
    val uri = localUri.toUri()
    val send = Intent(Intent.ACTION_SEND).setType(contentResolver.getType(uri) ?: "audio/*").putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(null, uri)
    startActivity(Intent.createChooser(send, null))
}

/** Picks one phone number of one contact. Needs no contacts permission: Android grants the picked row only. */
class PickPhoneNumber : ActivityResultContract<Unit, Uri?>() {
    override fun createIntent(context: Context, input: Unit) = Intent(Intent.ACTION_PICK).setType(Phone.CONTENT_TYPE)
    override fun parseResult(resultCode: Int, intent: Intent?) = intent?.data
}

fun Context.readPhoneNumber(picked: Uri): Pair<String?, String?>? =
    contentResolver.query(picked, arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) to it.getString(1) else null
    }
