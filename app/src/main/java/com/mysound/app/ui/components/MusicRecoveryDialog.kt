package com.mysound.app.ui.components

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mysound.app.ui.theme.BlueAccent
import com.mysound.app.util.MusicRecovery.RecoverableTrack
import com.mysound.app.viewmodel.MusicRecoveryViewModel
import java.util.Locale

/** L'activité qui contient ce composable (pour partager un ViewModel entre les écrans). */
fun Context.findActivity(): ComponentActivity? {
    var ctx: Context? = this
    while (ctx is ContextWrapper) {
        if (ctx is ComponentActivity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

/** Le ViewModel de récupération, partagé par toute l'activité (démarrage + Paramètres). */
@Composable
fun activityRecoveryViewModel(): MusicRecoveryViewModel {
    val activity = LocalContext.current.findActivity()
    return if (activity != null) viewModel(viewModelStoreOwner = activity) else viewModel()
}

/**
 * Fenêtre « Récupérer mes musiques » : la liste des musiques trouvées dans les dossiers
 * MySound, à cocher / décocher. À placer une seule fois, sous [com.mysound.app.ui.screens.PermissionGate].
 * [checkAtStartup] : propose la récupération tout seul si la bibliothèque est vide.
 */
@Composable
fun MusicRecoveryHost(checkAtStartup: Boolean = true) {
    val viewModel = activityRecoveryViewModel()
    val state by viewModel.state.collectAsState()

    LaunchedEffect(Unit) {
        if (checkAtStartup) viewModel.checkAtStartup()
    }

    val tracks = state.tracks ?: return
    val progress = state.importProgress
    val folders = tracks.map { it.folder }.distinct()
    val duplicates = tracks.count { it.isDuplicate }

    AlertDialog(
        onDismissRequest = { viewModel.dismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.fillMaxWidth(0.92f),
        title = { Text(if (state.fromStartup) "Retrouver tes musiques ?" else "Récupérer mes musiques") },
        text = {
            Column {
                if (progress != null) {
                    Text("Récupération en cours… ${progress.first} / ${progress.second}")
                    Spacer(modifier = Modifier.height(12.dp))
                    LinearProgressIndicator(
                        progress = if (progress.second > 0) progress.first.toFloat() / progress.second else 0f,
                        modifier = Modifier.fillMaxWidth(),
                        color = BlueAccent
                    )
                } else {
                    RecoveryList(state.selected, tracks, folders, duplicates, state.fromStartup, viewModel)
                }
            }
        },
        confirmButton = {
            if (progress == null) {
                Button(
                    onClick = { viewModel.importSelected() },
                    enabled = state.selected.isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(containerColor = BlueAccent, contentColor = Color.Black)
                ) {
                    Text("Récupérer (${state.selected.size})")
                }
            }
        },
        dismissButton = {
            if (progress == null) {
                TextButton(onClick = { viewModel.dismiss() }) {
                    Text(if (state.fromStartup) "Plus tard" else "Annuler", color = Color.Gray)
                }
            }
        }
    )
}

@Composable
private fun RecoveryList(
    selected: Set<String>,
    tracks: List<RecoverableTrack>,
    folders: List<String>,
    duplicates: Int,
    fromStartup: Boolean,
    viewModel: MusicRecoveryViewModel
) {
    Column {
        Text(
            text = buildString {
                append(
                    if (fromStartup) "Ta bibliothèque est vide, mais "
                    else ""
                )
                append(
                    "${tracks.size} musique(s) se trouvent dans " +
                            (if (folders.size > 1) "${folders.size} dossiers MySound" else "le dossier MySound") +
                            " de ton téléphone. Coche celles à remettre dans ta bibliothèque."
                )
                if (duplicates > 0) {
                    append(
                        "\n\n$duplicates doublon(s) (même musique en double ou déjà dans ta bibliothèque) " +
                                "sont décochés."
                    )
                }
            },
            fontSize = 14.sp
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${selected.size} / ${tracks.size} cochée(s)",
                color = Color.Gray,
                fontSize = 13.sp,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = { viewModel.selectAll(selected.size < tracks.size) }) {
                Text(
                    if (selected.size < tracks.size) "Tout cocher" else "Tout décocher",
                    color = BlueAccent
                )
            }
        }
        LazyColumn(modifier = Modifier.heightIn(max = 380.dp)) {
            items(tracks, key = { it.location }) { track ->
                RecoveryRow(
                    track = track,
                    checked = track.location in selected,
                    showFolder = folders.size > 1,
                    onToggle = { viewModel.toggle(track) }
                )
            }
        }
    }
}

@Composable
private fun RecoveryRow(
    track: RecoverableTrack,
    checked: Boolean,
    showFolder: Boolean,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = { onToggle() },
            colors = CheckboxDefaults.colors(checkedColor = BlueAccent, checkmarkColor = Color.Black)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val details = buildList {
                add(track.artist)
                if (track.durationSeconds > 0) add(formatDuration(track.durationSeconds))
                add(String.format(Locale.getDefault(), "%.1f Mo", track.sizeBytes / (1024.0 * 1024.0)))
            }.joinToString(" · ")
            Text(details, color = Color.Gray, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (showFolder) {
                Text(track.folder, color = Color.Gray, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (track.isDuplicate) {
                Text("Doublon", color = Color(0xFFFFB74D), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

private fun formatDuration(seconds: Int): String =
    String.format(Locale.getDefault(), "%d:%02d", seconds / 60, seconds % 60)
