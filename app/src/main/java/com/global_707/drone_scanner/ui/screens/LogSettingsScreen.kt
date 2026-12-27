package com.global_707.drone_scanner.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.global_707.drone_scanner.BuildConfig
import com.global_707.drone_scanner.R
import com.global_707.drone_scanner.data.AppLogger
import com.global_707.drone_scanner.data.AppPrefs
import com.global_707.drone_scanner.data.LogFileRef
import com.global_707.drone_scanner.data.LogFileStore
import com.global_707.drone_scanner.data.logging.DiagnosticPackage
import com.global_707.drone_scanner.data.logging.DiagnosticSanitizer
import com.global_707.drone_scanner.data.logging.LogEvent
import com.global_707.drone_scanner.data.logging.LogFilter
import com.global_707.drone_scanner.data.logging.LogJson
import com.global_707.drone_scanner.data.logging.LogLevel
import com.global_707.drone_scanner.data.logging.LogQueryResult
import com.global_707.drone_scanner.data.logging.LogTime
import com.global_707.drone_scanner.data.logging.PrivateLogStore
import com.global_707.drone_scanner.data.logging.StorageSummary
import com.global_707.drone_scanner.ui.components.SectionCard
import com.global_707.drone_scanner.ui.theme.AppMotion
import com.global_707.drone_scanner.ui.theme.DroneTypography
import com.global_707.drone_scanner.ui.theme.LocalDroneColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val VISIBLE_EVENT_LIMIT = 200
private const val VISIBLE_FILE_LIMIT = 5
private const val DIAGNOSTIC_SAMPLE_LIMIT = 20

/**
 * 日志与诊断。主视图与诊断预览共用同一 Shared Axis 转场和相同的页面外壳/卡片层级；
 * 事件区、单条详情统一使用 AppMotion.StateMs 的展开收起动画。
 */
@Composable
fun LogSettingsScreen(onBack: () -> Unit) {
    var showPreview by rememberSaveable { mutableStateOf(false) }
    var levelName by rememberSaveable { mutableStateOf<String?>(null) }
    var scopeFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var scanFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var eventsExpanded by rememberSaveable { mutableStateOf(false) }
    val shiftPx = with(LocalDensity.current) { AppMotion.NavShiftDp.dp.roundToPx() }
    val filter = LogFilter(scanId = scanFilter, level = LogLevel.parse(levelName), scope = scopeFilter)

    BackHandler { if (showPreview) showPreview = false else onBack() }

    AnimatedContent(
        targetState = showPreview,
        modifier = Modifier.fillMaxSize(),
        transitionSpec = { AppMotion.sharedAxisX(forward = targetState, shiftPx = shiftPx) },
        label = "logDiagnosticPreview",
    ) { preview ->
        if (preview) {
            DiagnosticPreviewContent(
                filter = filter,
                onBack = { showPreview = false },
            )
        } else {
            LogOverviewContent(
                filter = filter,
                onFilterChange = { changed ->
                    levelName = changed.level?.name
                    scopeFilter = changed.scope
                    scanFilter = changed.scanId
                },
                eventsExpanded = eventsExpanded,
                onEventsExpandedChange = { eventsExpanded = it },
                onOpenPreview = { showPreview = true },
                onBack = onBack,
            )
        }
    }
}

@Composable
private fun LogOverviewContent(
    filter: LogFilter,
    onFilterChange: (LogFilter) -> Unit,
    eventsExpanded: Boolean,
    onEventsExpandedChange: (Boolean) -> Unit,
    onOpenPreview: () -> Unit,
    onBack: () -> Unit,
) {
    val colors = LocalDroneColors.current
    val context = LocalContext.current
    val appContext = context.applicationContext
    val scope = rememberCoroutineScope()
    val status by AppLogger.state.collectAsState()

    var refreshTick by remember { mutableIntStateOf(0) }
    var summary by remember { mutableStateOf(StorageSummary()) }
    var legacyLogs by remember { mutableStateOf(emptyList<LogFileRef>()) }
    var query by remember { mutableStateOf<LogQueryResult?>(null) }
    var allRecent by remember { mutableStateOf(emptyList<LogEvent>()) }
    var eventsLoading by remember { mutableStateOf(false) }
    var clearNewDialog by remember { mutableStateOf(false) }
    var clearLegacyDialog by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }

    LaunchedEffect(refreshTick, status.currentFileName, status.enabled) {
        summary = AppLogger.storageSummary()
        legacyLogs = withContext(Dispatchers.IO) { LogFileStore.listLogs(appContext) }
    }
    LaunchedEffect(eventsExpanded, refreshTick, filter, status.currentFileName) {
        if (!eventsExpanded) return@LaunchedEffect
        eventsLoading = true
        try {
            query = AppLogger.queryLogs(filter, limit = VISIBLE_EVENT_LIMIT)
            allRecent = AppLogger.queryLogs(LogFilter(), limit = 1000).events
        } finally {
            eventsLoading = false
        }
    }

    val enabledAt = status.enabledAtMs?.let { LogTime.localDisplay(LogTime.isoUtc(it)) } ?: "—"
    val statusText = when {
        status.busy && status.enabled -> stringResource(R.string.log_record_switching)
        status.busy && !status.enabled -> stringResource(R.string.log_record_stopping)
        !status.enabled -> stringResource(R.string.log_record_off_desc)
        !status.healthy -> stringResource(R.string.log_record_unhealthy)
        else -> stringResource(R.string.log_record_on_desc, enabledAt)
    }
    val displayBytes = maxOf(summary.totalBytes, status.totalBytes)
    val displayCount = maxOf(summary.fileCount, status.fileCount)
    val usageFraction = (displayBytes.toFloat() / PrivateLogStore.MAX_TOTAL_BYTES).coerceIn(0f, 1f)
    val usageValue by animateFloatAsState(
        targetValue = usageFraction,
        animationSpec = tween(durationMillis = AppMotion.StateMs, easing = AppMotion.Easing),
        label = "logUsage",
    )
    val sessionOptions = allRecent.mapNotNull { it.scanId }.distinct().map { id ->
        val first = allRecent.firstOrNull { it.scanId == id }
        id to stringResource(
            R.string.log_session_format,
            id.takeLast(6),
            first?.ts?.let { LogTime.localDisplay(it) } ?: "—",
        )
    }

    SettingsScaffold(title = stringResource(R.string.log_settings), onBack = onBack) {
        // ---- 记录状态 ----
        SectionCard {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.log_record_title),
                        style = DroneTypography.body,
                        color = colors.foreground,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = statusText,
                        style = DroneTypography.caption,
                        color = if (status.enabled && !status.healthy) colors.warning else colors.mutedForeground,
                    )
                }
                Switch(
                    checked = status.enabled,
                    onCheckedChange = { AppLogger.setEnabled(appContext, it) },
                    enabled = !status.busy && !status.flushing,
                )
            }
            Spacer(Modifier.height(12.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(colors.muted),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(usageValue)
                        .fillMaxHeight()
                        .background(if (status.enabled && !status.healthy) colors.warning else colors.primary),
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(
                        R.string.log_record_storage,
                        AppLogger.formatSize(displayBytes),
                        AppLogger.formatSize(PrivateLogStore.MAX_TOTAL_BYTES),
                        displayCount,
                    ),
                    style = DroneTypography.caption,
                    color = colors.foreground,
                    modifier = Modifier.weight(1f),
                )
            }
            if (status.enabled && status.healthy) {
                summary.currentFile?.let { file ->
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.log_current_file, file),
                        style = DroneTypography.mono,
                        color = colors.mutedForeground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (status.droppedEvents > 0) {
                Spacer(Modifier.height(5.dp))
                Text(
                    text = stringResource(R.string.log_dropped, status.droppedEvents),
                    style = DroneTypography.caption,
                    color = colors.warning,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.log_record_local_only),
                style = DroneTypography.caption,
                color = colors.mutedForeground,
            )
        }

        Spacer(Modifier.height(12.dp))

        // ---- 脱敏诊断入口 ----
        SectionCard {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.diagnostic_section_title),
                        style = DroneTypography.body,
                        color = colors.foreground,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = stringResource(R.string.diagnostic_section_desc),
                        style = DroneTypography.caption,
                        color = colors.mutedForeground,
                    )
                }
                Button(onClick = onOpenPreview, enabled = displayCount > 0) {
                    Text(stringResource(R.string.diagnostic_preview_action))
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        // ---- 本机事件：可展开卡片 ----
        SectionCard {
            val chevronDescription = stringResource(
                if (eventsExpanded) R.string.log_events_hide else R.string.log_events_show,
            )
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onEventsExpandedChange(!eventsExpanded) }
                    .padding(vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.log_events_title),
                        style = DroneTypography.body,
                        color = colors.foreground,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.log_events_note),
                        style = DroneTypography.caption,
                        color = colors.warning,
                    )
                }
                AnimatedChevron(expanded = eventsExpanded, contentDescription = chevronDescription)
            }

            AnimatedVisibility(
                visible = eventsExpanded,
                enter = expandVertically(tween(AppMotion.StateMs, easing = AppMotion.Easing)) +
                    fadeIn(tween(AppMotion.StateMs, easing = AppMotion.Easing)),
                exit = shrinkVertically(tween(AppMotion.StateMs, easing = AppMotion.Easing)) +
                    fadeOut(tween(AppMotion.StateMs, easing = AppMotion.Easing)),
            ) {
                Column {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { refreshTick++ }) {
                            Text(stringResource(R.string.log_events_refresh))
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    FilterRail(
                        title = stringResource(R.string.log_filter_level),
                        options = listOf(
                            null to stringResource(R.string.log_filter_all),
                            LogLevel.ERROR to stringResource(R.string.log_level_error),
                            LogLevel.WARN to stringResource(R.string.log_level_warn),
                            LogLevel.INFO to stringResource(R.string.log_level_info),
                            LogLevel.DEBUG to stringResource(R.string.log_level_debug),
                        ),
                        selected = filter.level,
                        onSelected = { onFilterChange(filter.copy(level = it)) },
                    )
                    Spacer(Modifier.height(5.dp))
                    FilterRail(
                        title = stringResource(R.string.log_filter_scope),
                        options = listOf(
                            null to stringResource(R.string.log_filter_all),
                            "scan" to stringResource(R.string.log_scope_scan),
                            "ble" to stringResource(R.string.log_scope_ble),
                            "wifi" to stringResource(R.string.log_scope_wifi),
                            "rid" to stringResource(R.string.log_scope_rid),
                            "airspace" to stringResource(R.string.log_scope_airspace),
                            "runtime" to stringResource(R.string.log_scope_runtime),
                            "logging" to stringResource(R.string.log_scope_logging),
                            "crash" to stringResource(R.string.log_scope_crash),
                        ),
                        selected = filter.scope,
                        onSelected = { onFilterChange(filter.copy(scope = it)) },
                    )
                    Spacer(Modifier.height(5.dp))
                    FilterRail(
                        title = stringResource(R.string.log_filter_session),
                        options = listOf(null to stringResource(R.string.log_filter_all)) + sessionOptions,
                        selected = filter.scanId,
                        onSelected = { onFilterChange(filter.copy(scanId = it)) },
                    )
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(thickness = 1.dp, color = colors.border.copy(alpha = 0.45f))
                    Spacer(Modifier.height(6.dp))

                    val currentQuery = query
                    when {
                        eventsLoading -> Text(
                            text = stringResource(R.string.log_events_loading),
                            style = DroneTypography.caption,
                            color = colors.mutedForeground,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                        currentQuery == null || currentQuery.events.isEmpty() -> Text(
                            text = stringResource(R.string.log_events_empty),
                            style = DroneTypography.caption,
                            color = colors.mutedForeground,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                        else -> {
                            Text(
                                text = stringResource(
                                    R.string.log_events_limit,
                                    currentQuery.events.size,
                                    currentQuery.totalMatching,
                                ),
                                style = DroneTypography.caption,
                                color = colors.mutedForeground,
                                modifier = Modifier.padding(bottom = 3.dp),
                            )
                            if (currentQuery.skippedLines > 0) {
                                Text(
                                    text = stringResource(R.string.log_events_skipped, currentQuery.skippedLines),
                                    style = DroneTypography.caption,
                                    color = colors.warning,
                                    modifier = Modifier.padding(bottom = 3.dp),
                                )
                            }
                            // 最新事件在上；单条详情与顶层折叠共用同一时长/曲线。
                            val visible = currentQuery.events.asReversed()
                            visible.forEachIndexed { index, event ->
                                RawEventRow(event)
                                if (index != visible.lastIndex) {
                                    HorizontalDivider(thickness = 1.dp, color = colors.border.copy(alpha = 0.35f))
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(20.dp))

        // ---- 文件与清理 ----
        GroupTitle(title = stringResource(R.string.log_files_title))
        Spacer(Modifier.height(10.dp))
        SectionCard {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.log_files_total, displayCount, AppLogger.formatSize(displayBytes)),
                    style = DroneTypography.body,
                    color = colors.foreground,
                    modifier = Modifier.weight(1f),
                )
            }
            summary.files.take(VISIBLE_FILE_LIMIT).forEachIndexed { index, file ->
                Spacer(Modifier.height(7.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = file.name + if (file.isCurrent) " · " + stringResource(R.string.log_file_active) else "",
                        style = DroneTypography.mono,
                        color = if (file.isCurrent) colors.success else colors.mutedForeground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = AppLogger.formatSize(file.sizeBytes),
                        style = DroneTypography.caption,
                        color = colors.mutedForeground,
                    )
                }
                if (index != summary.files.take(VISIBLE_FILE_LIMIT).lastIndex) {
                    Spacer(Modifier.height(6.dp))
                    HorizontalDivider(thickness = 1.dp, color = colors.border.copy(alpha = 0.3f))
                }
            }
            if (summary.files.size > VISIBLE_FILE_LIMIT) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.log_files_more, summary.files.size - VISIBLE_FILE_LIMIT),
                    style = DroneTypography.caption,
                    color = colors.mutedForeground,
                )
            }
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = { clearNewDialog = true },
                enabled = displayCount > 0 && !clearing,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.danger),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.log_clear))
            }
        }

        if (legacyLogs.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            SectionCard {
                Text(
                    text = stringResource(R.string.log_legacy_title),
                    style = DroneTypography.body,
                    color = colors.foreground,
                )
                Spacer(Modifier.height(3.dp))
                val legacyBytes = legacyLogs.sumOf { it.sizeBytes }
                Text(
                    text = stringResource(R.string.log_legacy_summary, legacyLogs.size, AppLogger.formatSize(legacyBytes)),
                    style = DroneTypography.caption,
                    color = colors.mutedForeground,
                )
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(
                        onClick = { openLegacyDirectory(context) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.log_legacy_view))
                    }
                    OutlinedButton(
                        onClick = { clearLegacyDialog = true },
                        enabled = !clearing,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.log_legacy_clear))
                    }
                }
            }
        }
    }

    if (clearNewDialog) {
        AlertDialog(
            onDismissRequest = { clearNewDialog = false },
            title = { Text(stringResource(R.string.log_clear_confirm_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.log_clear_confirm_message,
                        displayCount,
                        AppLogger.formatSize(displayBytes),
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !clearing,
                    onClick = {
                        clearNewDialog = false
                        clearing = true
                        scope.launch {
                            val result = AppLogger.clearLogs()
                            clearing = false
                            toast(
                                context,
                                context.getString(
                                    if (result.removedNewFiles > 0) R.string.log_clear_done else R.string.log_clear_none,
                                    result.removedNewFiles,
                                ),
                            )
                            refreshTick++
                        }
                    },
                ) { Text(stringResource(R.string.log_clear_confirm_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { clearNewDialog = false }) {
                    Text(stringResource(R.string.log_clear_confirm_cancel))
                }
            },
        )
    }

    if (clearLegacyDialog) {
        val legacyBytes = legacyLogs.sumOf { it.sizeBytes }
        AlertDialog(
            onDismissRequest = { clearLegacyDialog = false },
            title = { Text(stringResource(R.string.log_legacy_clear_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.log_legacy_clear_message,
                        legacyLogs.size,
                        AppLogger.formatSize(legacyBytes),
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !clearing,
                    onClick = {
                        clearLegacyDialog = false
                        clearing = true
                        scope.launch {
                            val removed = withContext(Dispatchers.IO) { LogFileStore.clear(appContext) }
                            releaseLegacyTreePermission(appContext)
                            clearing = false
                            toast(
                                context,
                                context.getString(
                                    if (removed > 0) R.string.log_legacy_clear_done else R.string.log_legacy_clear_none,
                                    removed,
                                ),
                            )
                            refreshTick++
                        }
                    },
                ) { Text(stringResource(R.string.log_clear_confirm_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { clearLegacyDialog = false }) {
                    Text(stringResource(R.string.log_clear_confirm_cancel))
                }
            },
        )
    }
}

@Composable
private fun AnimatedChevron(expanded: Boolean, contentDescription: String?) {
    val colors = LocalDroneColors.current
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = AppMotion.StateMs, easing = AppMotion.Easing),
        label = "logChevron",
    )
    Icon(
        imageVector = Icons.Filled.KeyboardArrowDown,
        contentDescription = contentDescription,
        tint = colors.mutedForeground,
        modifier = Modifier.size(24.dp).rotate(rotation),
    )
}

@Composable
private fun <T> FilterRail(
    title: String,
    options: List<Pair<T?, String>>,
    selected: T?,
    onSelected: (T?) -> Unit,
) {
    val colors = LocalDroneColors.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = title,
            style = DroneTypography.label,
            color = colors.mutedForeground,
            modifier = Modifier.width(58.dp),
        )
        Row(
            Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            options.forEach { (value, label) ->
                FilterChip(
                    selected = value == selected,
                    onClick = { onSelected(value) },
                    shape = RoundedCornerShape(10.dp),
                    label = { Text(label, style = DroneTypography.label) },
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = colors.muted.copy(alpha = 0.6f),
                        labelColor = colors.mutedForeground,
                        selectedContainerColor = colors.primary.copy(alpha = 0.16f),
                        selectedLabelColor = colors.primary,
                    ),
                )
            }
        }
    }
}

@Composable
private fun RawEventRow(event: LogEvent) {
    val colors = LocalDroneColors.current
    var expanded by remember(event) { mutableStateOf(false) }
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable { expanded = !expanded }
                .padding(horizontal = 4.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LevelBadge(event.level)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = LogTime.localDisplay(event.ts),
                        style = DroneTypography.caption,
                        color = colors.mutedForeground,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = event.event,
                    style = DroneTypography.mono,
                    color = colors.foreground,
                )
                val meta = listOfNotNull(event.result, event.errorCode).joinToString(" · ")
                if (meta.isNotEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = meta,
                        style = DroneTypography.caption,
                        color = colors.mutedForeground,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            AnimatedChevron(expanded = expanded, contentDescription = null)
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(tween(AppMotion.StateMs, easing = AppMotion.Easing)) +
                fadeIn(tween(AppMotion.StateMs, easing = AppMotion.Easing)),
            exit = shrinkVertically(tween(AppMotion.StateMs, easing = AppMotion.Easing)) +
                fadeOut(tween(AppMotion.StateMs, easing = AppMotion.Easing)),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, end = 4.dp, bottom = 9.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.muted.copy(alpha = 0.55f))
                    .padding(12.dp),
            ) {
                Text(
                    text = LogJson.encodeEvent(event),
                    style = DroneTypography.mono,
                    color = colors.foreground,
                )
            }
        }
    }
}

@Composable
private fun LevelBadge(level: LogLevel) {
    val colors = LocalDroneColors.current
    val tint = when (level) {
        LogLevel.ERROR -> colors.danger
        LogLevel.WARN -> colors.warning
        LogLevel.INFO -> colors.primary
        LogLevel.DEBUG -> colors.mutedForeground
    }
    val label = stringResource(
        when (level) {
            LogLevel.ERROR -> R.string.log_level_error
            LogLevel.WARN -> R.string.log_level_warn
            LogLevel.INFO -> R.string.log_level_info
            LogLevel.DEBUG -> R.string.log_level_debug
        },
    )
    Box(
        Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(tint.copy(alpha = 0.14f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(text = label, style = DroneTypography.label, color = tint)
    }
}

@Composable
private fun DiagnosticPreviewContent(
    filter: LogFilter,
    onBack: () -> Unit,
) {
    val colors = LocalDroneColors.current
    val context = LocalContext.current
    val appContext = context.applicationContext
    val scope = rememberCoroutineScope()
    var rawQuery by remember { mutableStateOf<LogQueryResult?>(null) }
    var generatedAt by remember { mutableLongStateOf(0L) }
    var includeRaw by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var pendingPackage by remember { mutableStateOf<DiagnosticPackage?>(null) }
    val pathReplacements = remember(context) { diagnosticPathReplacements(context) }

    LaunchedEffect(filter) {
        generatedAt = System.currentTimeMillis()
        rawQuery = AppLogger.queryLogs(filter, limit = DiagnosticSanitizer.MAX_EXPORT_EVENTS)
    }

    val pkg = rawQuery?.let { query ->
        DiagnosticSanitizer.buildPackage(
            query = query,
            filter = filter,
            generatedAtMs = generatedAt,
            appVersion = BuildConfig.VERSION_NAME,
            versionCode = BuildConfig.VERSION_CODE.toLong(),
            desensitize = !includeRaw,
            pathReplacements = pathReplacements,
        )
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        val selected = pendingPackage
        pendingPackage = null
        if (uri == null || selected == null) return@rememberLauncherForActivityResult
        scope.launch {
            exporting = true
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = DiagnosticSanitizer.zipBytes(selected)
                    appContext.contentResolver.openOutputStream(uri, "w")?.use { it.write(bytes) }
                        ?: error("output stream unavailable")
                }.isSuccess
            }
            exporting = false
            toast(context, context.getString(if (ok) R.string.diagnostic_export_done else R.string.diagnostic_export_failed))
        }
    }

    SettingsScaffold(title = stringResource(R.string.diagnostic_title), onBack = onBack) {
        val currentQuery = rawQuery
        val currentPackage = pkg
        if (currentQuery == null || currentPackage == null) {
            Text(
                text = stringResource(R.string.diagnostic_preparing),
                style = DroneTypography.caption,
                color = colors.mutedForeground,
                modifier = Modifier.padding(vertical = 24.dp),
            )
        } else {
            val accent by animateColorAsState(
                targetValue = if (includeRaw) colors.danger else colors.primary,
                animationSpec = tween(durationMillis = AppMotion.StateMs, easing = AppMotion.Easing),
                label = "diagnosticAccent",
            )
            SectionCard {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(accent.copy(alpha = 0.14f))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = stringResource(
                                if (includeRaw) R.string.diagnostic_raw_badge else R.string.diagnostic_safe_badge,
                            ),
                            style = DroneTypography.label,
                            color = accent,
                        )
                    }
                    Text(
                        text = stringResource(
                            R.string.diagnostic_summary,
                            currentQuery.totalMatching,
                            currentPackage.events.size,
                            if (currentQuery.truncated) stringResource(R.string.diagnostic_truncated_suffix) else "",
                        ),
                        style = DroneTypography.caption,
                        color = colors.mutedForeground,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (currentQuery.skippedLines > 0) {
                    Spacer(Modifier.height(5.dp))
                    Text(
                        text = stringResource(R.string.diagnostic_skipped, currentQuery.skippedLines),
                        style = DroneTypography.caption,
                        color = colors.warning,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(
                        if (includeRaw) R.string.diagnostic_raw_option_warning else R.string.diagnostic_safe_notice,
                    ),
                    style = DroneTypography.caption,
                    color = if (includeRaw) colors.danger else colors.mutedForeground,
                )
            }

            if (currentPackage.events.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                SectionCard {
                    Text(
                        text = stringResource(
                            if (includeRaw) R.string.diagnostic_sample_title_raw else R.string.diagnostic_sample_title,
                            minOf(currentPackage.events.size, DIAGNOSTIC_SAMPLE_LIMIT),
                        ),
                        style = DroneTypography.body,
                        color = colors.foreground,
                    )
                    Spacer(Modifier.height(8.dp))
                    currentPackage.events.take(DIAGNOSTIC_SAMPLE_LIMIT).forEach { event ->
                        Text(
                            text = LogJson.encodeEvent(event),
                            style = DroneTypography.mono,
                            color = colors.foreground,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.muted.copy(alpha = 0.35f))
                                .padding(horizontal = 9.dp, vertical = 7.dp),
                        )
                    }
                }
            } else {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = stringResource(R.string.diagnostic_empty),
                    style = DroneTypography.caption,
                    color = colors.mutedForeground,
                )
            }

            Spacer(Modifier.height(12.dp))
            val canExport = currentPackage.events.isNotEmpty() && !exporting
            SectionCard {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = includeRaw,
                            enabled = canExport,
                            role = Role.Checkbox,
                            onValueChange = { includeRaw = it },
                        )
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.diagnostic_raw_option_title),
                            style = DroneTypography.body,
                            color = if (includeRaw) colors.danger else colors.foreground,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = stringResource(
                                if (includeRaw) R.string.diagnostic_raw_option_warning else R.string.diagnostic_raw_option_desc,
                            ),
                            style = DroneTypography.caption,
                            color = if (includeRaw) colors.danger else colors.mutedForeground,
                        )
                    }
                    Checkbox(
                        checked = includeRaw,
                        onCheckedChange = null,
                        enabled = canExport,
                        colors = CheckboxDefaults.colors(
                            checkedColor = colors.danger,
                            checkmarkColor = colors.primaryForeground,
                        ),
                    )
                }
            }

            if (currentPackage.events.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                if (!includeRaw) {
                    OutlinedButton(
                        onClick = {
                            val text = DiagnosticSanitizer.copyText(currentPackage)
                            if (text.isBlank()) {
                                toast(context, context.getString(R.string.diagnostic_copy_empty))
                            } else {
                                val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                manager.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.app_name), text))
                                toast(context, context.getString(R.string.diagnostic_copy_done))
                            }
                        },
                        enabled = canExport,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.diagnostic_copy))
                    }
                    Spacer(Modifier.height(8.dp))
                }
                Button(
                    onClick = {
                        pendingPackage = currentPackage
                        exportLauncher.launch(
                            DiagnosticSanitizer.suggestedFileName(generatedAt, desensitized = !includeRaw),
                        )
                    },
                    enabled = canExport,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = accent,
                        contentColor = colors.primaryForeground,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        stringResource(
                            if (includeRaw) R.string.diagnostic_export_raw else R.string.diagnostic_export,
                        ),
                    )
                }
            }
        }
    }
}

private fun diagnosticPathReplacements(context: Context): List<Pair<String, String>> {
    val result = ArrayList<Pair<String, String>>()
    fun add(path: String?, placeholder: String) {
        if (!path.isNullOrBlank()) result.add(path to placeholder)
    }
    add(context.noBackupFilesDir.absolutePath, "[APP_DATA]")
    add(context.filesDir.absolutePath, "[APP_DATA]")
    add(context.cacheDir.absolutePath, "[APP_DATA]")
    add(context.applicationInfo.dataDir, "[APP_DATA]")
    add(runCatching { Environment.getExternalStorageDirectory().absolutePath }.getOrNull(), "[EXTERNAL_STORAGE]")
    return result.distinctBy { it.first }.sortedByDescending { it.first.length }
}

private fun releaseLegacyTreePermission(context: Context) {
    val raw = AppPrefs.logTreeUri ?: return
    val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return
    val resolver = context.contentResolver
    val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    val first = runCatching { resolver.releasePersistableUriPermission(uri, flags) }.isSuccess
    val second = first || runCatching {
        resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }.isSuccess
    if (second) AppPrefs.saveLogTreeUri(null)
}

/**
 * 查看旧版日志所在位置。新版私有 JSONL 不调用此入口；旧版默认位置遵循原来的公开/外置路径。
 */
private fun openLegacyDirectory(context: Context) {
    val dirUri = LogFileStore.directoryViewUri(context)
    if (dirUri == null) {
        toast(context, context.getString(R.string.log_legacy_open_failed))
        return
    }
    val view = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(dirUri, DocumentsContract.Document.MIME_TYPE_DIR)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    if (runCatching { context.startActivity(Intent(view).setPackage(DOCUMENTS_UI_PACKAGE)) }.isSuccess) return
    if (runCatching { context.startActivity(view) }.isSuccess) return
    toast(context, context.getString(R.string.log_legacy_open_failed))
}

private const val DOCUMENTS_UI_PACKAGE = "com.android.documentsui"

private fun toast(context: Context, text: String) {
    runCatching { Toast.makeText(context, text, Toast.LENGTH_SHORT).show() }
}
