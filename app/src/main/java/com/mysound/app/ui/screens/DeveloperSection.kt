package com.mysound.app.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mysound.app.data.remote.ListeningReport
import com.mysound.app.data.update.ReleaseEntry
import com.mysound.app.data.update.UpdateRepository
import com.mysound.app.ui.components.findActivity
import com.mysound.app.ui.theme.BlueAccent
import com.mysound.app.util.DeveloperSettings
import com.mysound.app.viewmodel.UpdateViewModel
import kotlinx.coroutines.CancellationException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Carte « Mode développeur » des Paramètres : un interrupteur, et quand il est activé,
 * la liste de toutes les versions publiées sur GitHub, à installer d'un appui.
 */
@Composable
fun DeveloperSection() {
    val context = LocalContext.current
    remember { DeveloperSettings.init(context) }
    val enabled by DeveloperSettings.enabled.collectAsState()

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = Color(0xFF242424),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(imageVector = Icons.Default.Code, contentDescription = null, tint = BlueAccent)
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = "Mode développeur",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = enabled,
                    onCheckedChange = { DeveloperSettings.setEnabled(context, it) },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.Black,
                        checkedTrackColor = BlueAccent
                    )
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Permet d'installer n'importe quelle version de MySound publiée sur GitHub, " +
                        "y compris les compilations de test de la branche dev.",
                color = Color.Gray,
                fontSize = 14.sp
            )
            if (enabled) {
                Spacer(modifier = Modifier.height(16.dp))
                VersionList()
                Spacer(modifier = Modifier.height(16.dp))
                ListeningReportView()
            }
        }
    }
}

/** Déroulé de la dernière écoute en streaming, à copier pour comprendre une écoute lente. */
@Composable
private fun ListeningReportView() {
    val lines by ListeningReport.lines.collectAsState()
    val clipboard = LocalClipboardManager.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "Rapport de la dernière écoute",
            fontWeight = FontWeight.Bold,
            fontSize = 16.sp,
            modifier = Modifier.weight(1f)
        )
        if (lines.isNotEmpty()) {
            TextButton(onClick = { clipboard.setText(AnnotatedString(lines.joinToString("\n"))) }) {
                Text("Copier", color = BlueAccent)
            }
        }
    }
    Text(
        text = if (lines.isEmpty()) "Écoute une musique du Top ou d'une recherche, puis reviens ici."
               else lines.joinToString("\n"),
        color = Color.Gray,
        fontSize = 12.sp
    )
}

private sealed interface ReleasesState {
    data object Loading : ReleasesState
    data class Loaded(val releases: List<ReleaseEntry>) : ReleasesState
    data class Failed(val message: String) : ReleasesState
}

@Composable
private fun VersionList() {
    val context = LocalContext.current
    val repository = remember { UpdateRepository(context) }
    val installed = remember { repository.installedVersion() }
    // Même ViewModel que la fenêtre de mise à jour (MainActivity) : elle affiche le
    // téléchargement, les vérifications et l'installation.
    val activity = context.findActivity()
    val updateViewModel: UpdateViewModel =
        if (activity != null) viewModel(viewModelStoreOwner = activity) else viewModel()

    var reloadKey by remember { mutableIntStateOf(0) }
    var state by remember { mutableStateOf<ReleasesState>(ReleasesState.Loading) }

    LaunchedEffect(reloadKey) {
        state = ReleasesState.Loading
        state = try {
            ReleasesState.Loaded(repository.listReleases())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ReleasesState.Failed(e.message ?: "GitHub est injoignable.")
        }
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text("Versions sur GitHub", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Text("Installée : $installed", color = Color.Gray, fontSize = 13.sp)
        }
        IconButton(onClick = { reloadKey++ }, enabled = state !is ReleasesState.Loading) {
            Icon(Icons.Default.Refresh, contentDescription = "Actualiser", tint = Color.White)
        }
    }
    Spacer(modifier = Modifier.height(8.dp))

    when (val s = state) {
        ReleasesState.Loading -> Box(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.dp, color = BlueAccent)
        }

        is ReleasesState.Failed -> Text(
            "Impossible de charger les versions : ${s.message}",
            color = Color(0xFFEF5350),
            fontSize = 13.sp
        )

        is ReleasesState.Loaded -> {
            val devBuilds = s.releases.filter { it.isDevBuild }
            val official = s.releases.filterNot { it.isDevBuild }
            if (devBuilds.isNotEmpty()) {
                SectionLabel("Compilations automatiques")
                devBuilds.forEach { ReleaseRow(it, installed) { info -> updateViewModel.installVersion(info) } }
                Spacer(modifier = Modifier.height(12.dp))
            }
            SectionLabel("Versions officielles")
            if (official.isEmpty()) {
                Text("Aucune version officielle.", color = Color.Gray, fontSize = 13.sp)
            }
            official.forEach { ReleaseRow(it, installed) { info -> updateViewModel.installVersion(info) } }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                "Android refuse d'installer une version plus ancienne par-dessus une plus récente : " +
                        "il faut alors désinstaller MySound d'abord (tes musiques restent et peuvent " +
                        "être récupérées au démarrage).",
                color = Color.Gray,
                fontSize = 12.sp
            )
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text.uppercase(Locale.getDefault()),
        color = BlueAccent,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(vertical = 4.dp)
    )
}

@Composable
private fun ReleaseRow(
    release: ReleaseEntry,
    installed: String,
    onInstall: (com.mysound.app.data.update.UpdateInfo) -> Unit
) {
    val isInstalled = release.version != null && release.version == installed
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = if (release.isDevBuild) {
                    "Branche ${release.tag.removePrefix("build-")}" + (release.version?.let { " · $it" } ?: "")
                } else {
                    release.title
                },
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val subtitle = buildList {
                if (!release.isDevBuild) add(release.tag)
                formatDate(release.publishedAt)?.let { add(it) }
                release.info?.apkSizeBytes?.takeIf { it > 0 }?.let {
                    add(String.format(Locale.getDefault(), "%.0f Mo", it / (1024.0 * 1024.0)))
                }
            }.joinToString(" · ")
            Text(subtitle, color = Color.Gray, fontSize = 12.sp, maxLines = 1)
            if (release.isDevBuild && release.notes.isNotBlank()) {
                Text(
                    release.notes.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty(),
                    color = Color.Gray,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (isInstalled) {
                Text("Installée", color = BlueAccent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        val info = release.info
        if (info == null) {
            Text("Pas d'APK", color = Color.Gray, fontSize = 12.sp)
        } else {
            OutlinedButton(onClick = { onInstall(info) }) {
                Text(if (isInstalled) "Réinstaller" else "Installer", color = BlueAccent)
            }
        }
    }
}

private fun formatDate(iso: String): String? = runCatching {
    // GitHub : « 2026-12-15T16:37:23Z » (UTC). SimpleDateFormat marche dès Android 7.
    val parser = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
    val date = parser.parse(iso) ?: return null
    SimpleDateFormat("d MMM yyyy, HH:mm", Locale.FRENCH).format(date)
}.getOrNull()
