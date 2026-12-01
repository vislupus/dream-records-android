package com.vislupus.dream_records.ui.screens

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vislupus.dream_records.BuildConfig
import com.vislupus.dream_records.config.AppConfig
import com.vislupus.dream_records.config.LocalStrings
import com.vislupus.dream_records.config.Strings
import com.vislupus.dream_records.data.settings.Settings
import com.vislupus.dream_records.transcription.ConnectionTest
import com.vislupus.dream_records.transcription.Provider
import com.vislupus.dream_records.ui.AppViewModel
import com.vislupus.dream_records.ui.components.AppCard
import com.vislupus.dream_records.ui.components.Lucide
import com.vislupus.dream_records.ui.components.LucideIcon
import com.vislupus.dream_records.ui.components.ScreenTitle
import com.vislupus.dream_records.ui.components.SectionHeader
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Language, auto-stop timeout, API keys and models, export/import. Last tab in the bottom menu. */
@Composable
fun SettingsScreen(vm: AppViewModel) {
    val s = LocalStrings.current
    val context = LocalContext.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val dataBusy by vm.dataBusy.collectAsStateWithLifecycle()

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.import(uri, onDone = { vm.toast(s.importDone(it.recordings, it.tags, it.audioRestored)) }, onError = { vm.toast(s.importFailed(it)) })
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding()
            .padding(horizontal = AppConfig.Layout.screenPadding).padding(top = AppConfig.Layout.screenPadding, bottom = AppConfig.Layout.sectionSpacing),
    ) {
        ScreenTitle(s.settingsTitle)

        // ---- Language
        SettingRow(icon = Lucide.Languages, title = s.language) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Strings.ALL.forEach { lang ->
                    Choice(lang.languageName, selected = settings.languageCode == lang.languageCode) { vm.launch { vm.settingsStore.setLanguage(lang.languageCode) } }
                }
            }
        }

        // ---- Recording
        SectionHeader(s.sectionRecording)
        SettingRow(icon = Lucide.Clock, title = s.silenceTimeout, subtitle = s.silenceTimeoutHint) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AppConfig.Recording.SILENCE_TIMEOUT_OPTIONS_MIN.forEach { m ->
                    Choice("$m", selected = settings.silenceTimeoutMin == m) { vm.launch { vm.settingsStore.setSilenceTimeout(m) } }
                }
            }
            Text(s.minutesShort, style = MaterialTheme.typography.bodySmall, color = AppConfig.Theme.onSurfaceFaint, modifier = Modifier.padding(top = 4.dp))
        }

        // ---- Transcription
        SectionHeader(s.sectionTranscription)
        Provider.entries.forEach { p -> ProviderSettings(vm, p, settings) }
        SettingRow(icon = Lucide.Languages, title = s.transcriptionLanguage, subtitle = s.transcriptionLanguageHint) {
            val spoken = rememberCommittedText(settings.spokenLanguage) { vm.launch { vm.settingsStore.setSpokenLanguage(it) } }
            KeyField(spoken, secret = false, placeholder = "en")
        }
        Text(s.apiKeyHint, style = MaterialTheme.typography.bodySmall, color = AppConfig.Theme.onSurfaceFaint, modifier = Modifier.padding(top = 6.dp))
        Text(s.modelHint, style = MaterialTheme.typography.bodySmall, color = AppConfig.Theme.onSurfaceFaint, modifier = Modifier.padding(top = 4.dp))

        // ---- Data
        SectionHeader(s.sectionData)
        AppCard {
            Column {
                ActionButton(Lucide.Download, if (dataBusy) s.working else s.exportData, s.exportHint, enabled = !dataBusy) {
                    vm.export(
                        onDone = { file ->
                            vm.toast(s.exportDone(file.name))
                            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                            val send = Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            context.startActivity(Intent.createChooser(send, s.share))
                        },
                        onError = { vm.toast("${s.error}: $it") },
                    )
                }
                Spacer(Modifier.height(AppConfig.Layout.itemSpacing))
                ActionButton(Lucide.Upload, if (dataBusy) s.working else s.importData, s.importHint, enabled = !dataBusy) {
                    importLauncher.launch(arrayOf("application/zip", "application/x-yaml", "text/yaml", "text/plain", "application/octet-stream", "*/*"))
                }
            }
        }

        // ---- About
        SectionHeader(s.sectionAbout)
        Row(verticalAlignment = Alignment.CenterVertically) {
            LucideIcon(Lucide.FolderLock, size = AppConfig.Layout.iconSizeSmall, tint = AppConfig.Theme.onSurfaceFaint)
            Spacer(Modifier.width(8.dp))
            Text(s.storageLocation, style = MaterialTheme.typography.bodySmall, color = AppConfig.Theme.onSurfaceMuted)
        }
        Spacer(Modifier.height(4.dp))
        Text("${s.version} ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall, color = AppConfig.Theme.onSurfaceFaint)
    }
}

@Composable
private fun SettingRow(icon: Int, title: String, subtitle: String? = null, content: @Composable () -> Unit) {
    AppCard(Modifier.padding(bottom = AppConfig.Layout.itemSpacing)) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LucideIcon(icon, size = AppConfig.Layout.iconSizeSmall, tint = AppConfig.Theme.accent)
                Spacer(Modifier.width(10.dp))
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = AppConfig.Theme.onSurfaceMuted, modifier = Modifier.padding(top = 4.dp)) }
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label,
        style = MaterialTheme.typography.labelMedium,
        color = if (selected) AppConfig.Theme.onAccent else AppConfig.Theme.onSurfaceMuted,
        modifier = Modifier
            .clip(MaterialTheme.shapes.small)
            .background(if (selected) AppConfig.Theme.accent else AppConfig.Theme.surfaceElevated)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
    )
}

/**
 * API key, model ID and "Test connection" for one provider. The test uses what is on screen right
 * now, even if it has not been saved yet, so you can try a model ID before keeping it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProviderSettings(vm: AppViewModel, provider: Provider, settings: Settings) {
    val s = LocalStrings.current
    val scope = rememberCoroutineScope()
    val key = rememberCommittedText(provider.apiKey(settings)) { v ->
        vm.launch {
            when (provider) {
                Provider.GEMINI -> vm.settingsStore.setGeminiKey(v)
                Provider.GROQ -> vm.settingsStore.setGroqKey(v)
                Provider.ELEVENLABS -> vm.settingsStore.setElevenLabsKey(v)
            }
        }
    }
    val model = rememberCommittedText(provider.modelSetting(settings)) { v ->
        vm.launch {
            when (provider) {
                Provider.GEMINI -> vm.settingsStore.setGeminiModel(v)
                Provider.GROQ -> vm.settingsStore.setGroqModel(v)
                Provider.ELEVENLABS -> vm.settingsStore.setElevenLabsModel(v)
            }
        }
    }
    val effectiveModel = model.value.trim().ifBlank { provider.defaultModel }
    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<ConnectionTest?>(null) }
    // A result only describes the values it was run with.
    LaunchedEffect(key.value.trim(), effectiveModel) { result = null }

    val (icon, title) = when (provider) {
        Provider.GEMINI -> Lucide.Sparkles to s.geminiKey
        Provider.GROQ -> Lucide.Zap to s.groqKey
        Provider.ELEVENLABS -> Lucide.AudioLines to s.elevenLabsKey
    }
    SettingRow(icon = icon, title = title) {
        KeyField(key)
        Spacer(Modifier.height(10.dp))
        Text(s.model, style = MaterialTheme.typography.bodySmall, color = AppConfig.Theme.onSurfaceMuted)
        Spacer(Modifier.height(4.dp))
        KeyField(model, secret = false, placeholder = provider.defaultModel)
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            provider.suggestedModels.forEach { m ->
                Choice(m, selected = effectiveModel == m) { model.value = m }
            }
        }
        Spacer(Modifier.height(10.dp))
        Button(
            onClick = {
                val k = key.value.trim()
                val m = effectiveModel
                testing = true
                result = null
                scope.launch {
                    try {
                        val r = vm.testConnection(provider, provider.withCredentials(settings, k, m))
                        // Ignore the answer if the fields were edited while it was on its way.
                        if (key.value.trim() == k && model.value.trim().ifBlank { provider.defaultModel } == m) result = r
                    } finally { testing = false }
                }
            },
            enabled = !testing,
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.small,
            colors = ButtonDefaults.buttonColors(
                containerColor = AppConfig.Theme.surfaceElevated, contentColor = AppConfig.Theme.accent,
                disabledContainerColor = AppConfig.Theme.surfaceElevated, disabledContentColor = AppConfig.Theme.onSurfaceMuted,
            ),
        ) {
            LucideIcon(if (testing) Lucide.Loader else Lucide.CheckCheck, size = AppConfig.Layout.iconSizeSmall,
                tint = if (testing) AppConfig.Theme.onSurfaceMuted else AppConfig.Theme.accent)
            Spacer(Modifier.width(8.dp))
            Text(if (testing) s.testingConnection else s.testConnection)
        }
        result?.let { ConnectionResult(it) }
    }
}

@Composable
private fun ConnectionResult(r: ConnectionTest) {
    val s = LocalStrings.current
    val ok = r is ConnectionTest.Ok
    val message = when (r) {
        is ConnectionTest.Ok -> s.connectionOk(r.model)
        is ConnectionTest.Failed -> when (r.reason) {
            ConnectionTest.Reason.NO_KEY -> s.connectionNoKey
            ConnectionTest.Reason.OFFLINE -> s.offline
            ConnectionTest.Reason.NETWORK -> s.connectionNetworkError
            ConnectionTest.Reason.BAD_KEY -> s.connectionBadKey
            ConnectionTest.Reason.BAD_MODEL -> s.connectionBadModel(r.model)
            ConnectionTest.Reason.OTHER -> s.connectionFailed
        }
    }
    val color = if (ok) AppConfig.Theme.success else AppConfig.Theme.danger
    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        LucideIcon(if (ok) Lucide.Check else Lucide.Alert, size = AppConfig.Layout.iconSizeSmall, tint = color)
        Spacer(Modifier.width(8.dp))
        Text(message, style = MaterialTheme.typography.bodySmall, color = color)
    }
    // The provider's own words help most when something unexpected went wrong.
    if (r is ConnectionTest.Failed && r.detail.isNotBlank()) {
        Text(r.detail, style = MaterialTheme.typography.bodySmall, color = AppConfig.Theme.onSurfaceMuted, maxLines = 4,
            modifier = Modifier.padding(top = 4.dp))
    }
}

/**
 * Local text for a settings field, saved a moment after you stop typing. It follows the stored
 * value when that changes elsewhere (e.g. settings finish loading), but never overwrites what you
 * are typing with the value it saved a moment ago.
 */
@Composable
private fun rememberCommittedText(saved: String, onCommit: (String) -> Unit): MutableState<String> {
    val local = remember { mutableStateOf(saved) }
    var expected by remember { mutableStateOf(saved) }   // what the store should hold after our last commit
    LaunchedEffect(saved) { if (saved != expected) { local.value = saved; expected = saved } }
    LaunchedEffect(local.value) {
        val v = local.value.trim()
        if (v != expected) { delay(AppConfig.Player.AUTOSAVE_DEBOUNCE_MS); expected = v; onCommit(v) }
    }
    return local
}

@Composable
private fun KeyField(state: MutableState<String>, secret: Boolean = true, placeholder: String = "") {
    var reveal by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = state.value,
        onValueChange = { state.value = it },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        placeholder = { Text(placeholder, color = AppConfig.Theme.onSurfaceFaint) },
        // Keys and model IDs are exact strings: no autocorrect, no capital first letter.
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
        visualTransformation = if (secret && !reveal) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon = if (secret) {
            { LucideIcon(Lucide.Key, size = AppConfig.Layout.iconSizeSmall, tint = if (reveal) AppConfig.Theme.accent else AppConfig.Theme.onSurfaceFaint, modifier = Modifier.clickable { reveal = !reveal }) }
        } else null,
        shape = MaterialTheme.shapes.small,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = AppConfig.Theme.accent, unfocusedBorderColor = AppConfig.Theme.surfaceBorder,
            focusedContainerColor = AppConfig.Theme.surfaceElevated, unfocusedContainerColor = AppConfig.Theme.surfaceElevated,
            cursorColor = AppConfig.Theme.accent,
        ),
    )
}

@Composable
private fun ActionButton(icon: Int, title: String, hint: String, enabled: Boolean = true, onClick: () -> Unit) {
    Column {
        Button(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.small,
            colors = ButtonDefaults.buttonColors(
                containerColor = AppConfig.Theme.surfaceElevated, contentColor = AppConfig.Theme.accent,
                disabledContainerColor = AppConfig.Theme.surfaceElevated, disabledContentColor = AppConfig.Theme.onSurfaceMuted,
            ),
        ) {
            LucideIcon(if (enabled) icon else Lucide.Loader, size = AppConfig.Layout.iconSizeSmall, tint = if (enabled) AppConfig.Theme.accent else AppConfig.Theme.onSurfaceMuted)
            Spacer(Modifier.width(8.dp))
            Text(title)
        }
        Text(hint, style = MaterialTheme.typography.bodySmall, color = AppConfig.Theme.onSurfaceFaint, modifier = Modifier.padding(top = 4.dp))
    }
}
