package io.github.grapedjuice.ytmrs.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.grapedjuice.ytmrs.BuildConfig
import io.github.grapedjuice.ytmrs.R
import io.github.grapedjuice.ytmrs.player.DevLog
import io.github.grapedjuice.ytmrs.player.SoundOrigin
import io.github.grapedjuice.ytmrs.ui.AppModel
import io.github.grapedjuice.ytmrs.ui.Icons
import io.github.grapedjuice.ytmrs.ui.LocalUi
import io.github.grapedjuice.ytmrs.ui.SettingsPage
import io.github.grapedjuice.ytmrs.ui.Ytm
import kotlinx.coroutines.launch

/** Settings › Developer options (lean essential diagnostics only). */
internal val developerSection = SettingsSection(
    page = SettingsPage.Developer,
    group = R.string.grp_app,
    icon = Icons.Code,
    title = R.string.set_developer,
    detail = { stringResource(R.string.dev_detail) },
    words = "developer debug diagnostics log cache jiosaavn quality bitrate stream",
) { DeveloperPage(it) }

@Composable
private fun DeveloperPage(model: AppModel) {
    val context = LocalContext.current
    val ui = LocalUi.current
    val scope = rememberCoroutineScope()
    val services = model.services

    val sound by services.sound.collectAsState()
    val online by services.online.collectAsState()
    val jsEnabled by services.jioSaavn.enabled.collectAsState()
    val jsFallback by services.jioSaavn.albumFallback.collectAsState()
    val logs by DevLog.entries.collectAsState()

    var cacheBytes by remember { mutableLongStateOf(0L) }
    var offlineBytes by remember { mutableLongStateOf(0L) }

    LaunchedEffect(Unit) {
        cacheBytes = runCatching { services.songCache.bytes() }.getOrDefault(0L)
        offlineBytes = runCatching { services.offline.bytes() }.getOrDefault(0L)
    }

    val originText = when (val o = sound?.origin) {
        is SoundOrigin.Source -> o.name.ifBlank { stringResource(R.string.dev_origin_external) }
        is SoundOrigin.YouTube -> stringResource(if (o.premium) R.string.dev_origin_yt_premium else R.string.dev_origin_yt)
        SoundOrigin.Downloaded -> stringResource(R.string.dev_origin_offline)
        null -> stringResource(R.string.dev_origin_idle)
    }
    val streamDetail = if (sound != null) {
        listOfNotNull(
            originText,
            sound?.codec,
            sound?.kbps?.let { stringResource(R.string.sound_kbps, it) },
            sound?.khz?.let { stringResource(R.string.sound_khz, it) },
        ).joinToString(" • ")
    } else {
        stringResource(R.string.dev_nothing_playing)
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Group(stringResource(R.string.dev_grp_app)) {
            NavRow(
                Icons.Info,
                stringResource(R.string.dev_app_name),
                stringResource(R.string.dev_version_detail, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                chevron = false,
            ) {}
            Divider()
            NavRow(Icons.Shield, stringResource(R.string.dev_package), BuildConfig.APPLICATION_ID, chevron = false) {}
        }

        Group(stringResource(R.string.dev_grp_playback)) {
            NavRow(Icons.Disc, stringResource(R.string.dev_active_stream), streamDetail, chevron = false) {}
            Divider()
            NavRow(
                Icons.Info,
                stringResource(R.string.dev_network),
                stringResource(
                    R.string.dev_network_detail,
                    stringResource(if (online) R.string.dev_online else R.string.dev_offline),
                    stringResource(if (services.isMetered()) R.string.dev_metered else R.string.dev_unmetered),
                    services.resolver.onHls.toString(),
                ),
                chevron = false,
            ) {}
            sound?.videoId?.let { vid ->
                Divider()
                NavRow(Icons.Info, stringResource(R.string.dev_track_id), vid, chevron = false) {}
            }
        }

        Group(stringResource(R.string.dev_grp_jiosaavn)) {
            Toggle(
                stringResource(R.string.dev_jiosaavn_primary),
                stringResource(R.string.dev_jiosaavn_primary_detail),
                jsEnabled,
            ) { services.jioSaavn.setEnabled(it) }
            Divider()
            Toggle(
                stringResource(R.string.dev_jiosaavn_fallback),
                stringResource(R.string.dev_jiosaavn_fallback_detail),
                jsFallback,
            ) { services.jioSaavn.setAlbumFallback(it) }
        }

        Group(stringResource(R.string.dev_grp_storage)) {
            NavRow(
                Icons.Trash,
                stringResource(R.string.dev_audio_cache),
                stringResource(R.string.dev_audio_cache_detail, Formatter.formatShortFileSize(context, cacheBytes)),
                chevron = false,
            ) {
                scope.launch {
                    try {
                        services.songCache.clear()
                    } catch (_: Exception) {
                    }
                    cacheBytes = runCatching { services.songCache.bytes() }.getOrDefault(0L)
                    ui.toast(ui.string(R.string.dev_audio_cache_cleared))
                }
            }
            Divider()
            NavRow(
                Icons.Download,
                stringResource(R.string.dev_offline_downloads),
                Formatter.formatShortFileSize(context, offlineBytes),
                chevron = false,
            ) {}
        }

        Group(stringResource(R.string.dev_grp_log, logs.size)) {
            NavRow(
                Icons.Copy,
                stringResource(R.string.dev_copy_logs),
                stringResource(R.string.dev_copy_logs_detail),
                chevron = false,
            ) {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("ytm-plus-logs", logs.joinToString("\n")))
                ui.toast(ui.string(R.string.dev_logs_copied))
            }
            Divider()
            NavRow(
                Icons.Trash,
                stringResource(R.string.dev_clear_logs),
                stringResource(R.string.dev_clear_logs_detail),
                chevron = false,
            ) {
                DevLog.clear()
                ui.toast(ui.string(R.string.dev_logs_cleared))
            }
        }

        if (logs.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Ytm.surface)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                logs.takeLast(25).asReversed().forEach { line ->
                    Text(
                        text = line,
                        color = Ytm.dim,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 14.sp,
                    )
                }
            }
        }
    }
}
