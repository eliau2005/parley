package app.parley.library

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CallMade
import androidx.compose.material.icons.automirrored.outlined.CallReceived
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.HeadsetOff
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.SpeakerNotesOff
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.parley.R
import app.parley.core.AudioLocation
import app.parley.core.Direction
import app.parley.core.LibraryItem
import app.parley.core.Recording
import app.parley.core.TranscriptStatus
import app.parley.ui.common.Avatar
import app.parley.ui.common.Formats
import app.parley.ui.common.asContent
import app.parley.ui.common.clockDuration
import app.parley.ui.common.displayName
import app.parley.ui.common.groupColors
import app.parley.ui.common.highlighted
import app.parley.ui.common.partyName
import app.parley.ui.common.sharedAvatar

@Composable
fun CallRow(
    item: LibraryItem, query: String, backupOn: Boolean, formats: Formats, shapes: ListItemShapes, onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val call = item.recording
    val name = call.partyName()
    val snippet = item.snippet
    val description = describe(call, name, backupOn, formats, snippet)
    SegmentedListItem(
        onClick, shapes,
        modifier.clearAndSetSemantics {
            contentDescription = description
            role = Role.Button
            onClick { onClick(); true }
        },
        colors = groupColors(), verticalAlignment = Alignment.Top,
        leadingContent = { Avatar(call.contactName, call.partyKey, Modifier.sharedAvatar(callAvatarKey(call.id))) },
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(marked(name, query), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMediumEmphasized)
                Spacer(Modifier.width(12.dp))
                Text(formats.time(call.startedAt), style = MaterialTheme.typography.bodySmall, maxLines = 1,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(call.direction.icon, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(6.dp))
                Text(
                    stringResource(R.string.app_and_duration, call.app.displayName(), clockDuration(call.durationMs)),
                    Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(12.dp))
                TranscriptMark(call.transcriptStatus)
                // Without backup every call is only on the phone, and saying so on each row says nothing.
                if (backupOn || call.location != AudioLocation.PHONE_ONLY) Icon(
                    call.location.icon, null, Modifier.padding(start = 8.dp).size(18.dp),
                    tint = when (call.location) {
                        AudioLocation.MISSING -> MaterialTheme.colorScheme.error
                        AudioLocation.PHONE_ONLY -> MaterialTheme.colorScheme.outline
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            if (snippet != null) {
                // Three lines, so that with very large text the word that was found is still in view.
                Text(marked(snippet, query), Modifier.padding(top = 6.dp), maxLines = 3, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium.asContent())
            }
        }
    }
}

/** Joins the avatar in a list with the one at the top of the call. */
fun callAvatarKey(callId: String) = "call-$callId"

@Composable
private fun marked(text: String, query: String) = MaterialTheme.colorScheme.run {
    remember(text, query, this) { highlighted(text, query, tertiaryContainer, onTertiaryContainer) }
}

@Composable
private fun TranscriptMark(status: TranscriptStatus) {
    val scheme = MaterialTheme.colorScheme
    Icon(status.icon, null, Modifier.size(18.dp), tint = when (status) {
        TranscriptStatus.RUNNING -> scheme.primary
        TranscriptStatus.DONE -> scheme.onSurfaceVariant
        TranscriptStatus.FAILED -> scheme.error
        else -> scheme.outline
    })
}

/** One sentence for screen readers, instead of six fragments and two unexplained icons. */
@Composable
private fun describe(call: Recording, name: String, backupOn: Boolean, formats: Formats, snippet: String?): String = listOfNotNull(
    stringResource(
        when (call.direction) {
            Direction.INCOMING -> R.string.row_incoming
            Direction.OUTGOING -> R.string.row_outgoing
            Direction.UNKNOWN -> R.string.row_unknown
        },
        name, call.app.displayName(), formats.time(call.startedAt), formats.spokenDuration(call.durationMs),
    ),
    stringResource(call.transcriptStatus.label),
    stringResource(call.location.label(backupOn)),
    snippet,
).joinToString(". ")

private val Direction.icon: ImageVector
    get() = when (this) {
        Direction.INCOMING -> Icons.AutoMirrored.Outlined.CallReceived
        Direction.OUTGOING -> Icons.AutoMirrored.Outlined.CallMade
        Direction.UNKNOWN -> Icons.Outlined.Call
    }

private val TranscriptStatus.icon: ImageVector
    get() = when (this) {
        TranscriptStatus.DONE -> Icons.AutoMirrored.Outlined.Notes
        // Still, although work goes on: a list must not have moving parts. The status line above it moves.
        TranscriptStatus.RUNNING -> Icons.Outlined.GraphicEq
        TranscriptStatus.QUEUED -> Icons.Outlined.HourglassEmpty
        TranscriptStatus.NONE -> Icons.Outlined.SpeakerNotesOff
        TranscriptStatus.NO_SPEECH -> Icons.AutoMirrored.Outlined.VolumeOff
        TranscriptStatus.FAILED -> Icons.Outlined.ErrorOutline
    }

val TranscriptStatus.label: Int
    get() = when (this) {
        TranscriptStatus.NONE -> R.string.transcript_none
        TranscriptStatus.QUEUED -> R.string.transcript_queued
        TranscriptStatus.RUNNING -> R.string.transcript_running
        TranscriptStatus.DONE -> R.string.transcript_done
        TranscriptStatus.NO_SPEECH -> R.string.transcript_no_speech
        TranscriptStatus.FAILED -> R.string.transcript_failed
    }

val AudioLocation.icon: ImageVector
    get() = when (this) {
        AudioLocation.PHONE_ONLY -> Icons.Outlined.CloudOff
        AudioLocation.PHONE_AND_CLOUD -> Icons.Outlined.CloudDone
        AudioLocation.CLOUD_ONLY -> Icons.Outlined.Cloud
        AudioLocation.MISSING -> Icons.Outlined.HeadsetOff
    }

fun AudioLocation.label(backupOn: Boolean): Int = when (this) {
    AudioLocation.PHONE_ONLY -> if (backupOn) R.string.location_not_backed_up else R.string.location_phone
    AudioLocation.PHONE_AND_CLOUD -> R.string.location_both
    AudioLocation.CLOUD_ONLY -> R.string.location_drive
    AudioLocation.MISSING -> R.string.location_missing
}
