package com.switchmate

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.switchmate.model.AppPolicy
import com.switchmate.model.LogEntry
import com.switchmate.model.Policies
import com.switchmate.model.SwitchState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val appListReload = MutableStateFlow(0)

class MainActivity : ComponentActivity() {
    private val requestInstalledApps = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { appListReload.value += 1 }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
            }
        }
        if (!AppListSource.isInstalledAppsGranted(this)) {
            runCatching {
                requestInstalledApps.launch(AppListSource.CN_INSTALLED_APPS_PERMISSION)
            }
        }
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    GuardScreen()
                }
            }
        }
    }
}

private val DarkColors = darkColorScheme(
    primary = Color(0xFF8CA6FF),
    onPrimary = Color(0xFF101731),
    surface = Color(0xFF161B26),
    surfaceVariant = Color(0xFF222A3A),
    background = Color(0xFF0F131C),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF3F5FD6),
    onPrimary = Color.White,
    surface = Color(0xFFF7F9FF),
    surfaceVariant = Color(0xFFE8ECF7),
    background = Color(0xFFF3F5FB),
)

private data class AppItem(
    val packageName: String,
    val label: String,
    val icon: Drawable?,
    val isSystem: Boolean,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GuardScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var policies by remember { mutableStateOf(PolicyStore.loadPolicies(context)) }
    var apps by remember { mutableStateOf<List<AppItem>>(emptyList()) }
    var logs by remember { mutableStateOf<List<LogEntry>>(emptyList()) }
    var rootOk by remember { mutableStateOf<Boolean?>(null) }
    var rootMessage by remember { mutableStateOf("") }
    var serviceRunning by remember { mutableStateOf(GuardService.isRunning()) }
    var tick by remember { mutableStateOf(0) }
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(0) } // 0 全部 / 1 已配置 / 2 第三方 / 3 系统
    var batchDialog by remember { mutableStateOf(false) }
    var showLogs by remember { mutableStateOf(false) }
    var toast by remember { mutableStateOf("") }
    var appsPermGranted by remember { mutableStateOf(true) }
    val reload by appListReload.collectAsState()

    fun commit(next: Policies) {
        policies = next
        PolicyStore.savePolicies(context, next)
        if (GuardService.isRunning()) {
            scope.launch(Dispatchers.IO) { PolicyEngine.updatePolicies(next) }
        }
    }

    LaunchedEffect(reload) {
        appsPermGranted = AppListSource.isInstalledAppsGranted(context)
        apps = withContext(Dispatchers.Default) { loadApps(context) }
    }

    LaunchedEffect(Unit) {
        val check = withContext(Dispatchers.IO) { RootShell.checkRoot() }
        rootOk = check.ok && check.stdout.contains("root")
        rootMessage = if (rootOk == true) "Root 已就绪 (${ForegroundDetector.activeMode})" else check.stderr
        while (true) {
            tick++
            serviceRunning = GuardService.isRunning()
            logs = PolicyStore.loadLogs(context)
            delay(1000)
        }
    }

    // tick 触发对 PolicyEngine 易变状态的读取
    @Suppress("UNUSED_VARIABLE") val snapshotTick = tick
    val curSwitches = PolicyEngine.currentSwitches
    val curPkg = PolicyEngine.currentForeground
    val curEvent = PolicyEngine.lastEvent
    val curLabel = apps.firstOrNull { it.packageName == curPkg }?.label ?: curPkg ?: "无"

    Scaffold(topBar = {
        TopAppBar(title = {
            Column {
                Text("场景开关", fontWeight = FontWeight.Bold)
                Text("独立 Root 版 · 管理全部应用的系统开关", fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        })
    }) { pad ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 48.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                StatusCard(
                    rootOk = rootOk,
                    rootMessage = rootMessage,
                    serviceRunning = serviceRunning,
                    masterOn = policies.masterEnabled,
                    foregroundLabel = curLabel,
                    switches = curSwitches,
                    event = curEvent + (ForegroundDetector.lastError?.let { " | $it" } ?: ""),
                    onToggleService = {
                        if (serviceRunning) {
                            GuardService.stop(context)
                        } else {
                            scope.launch(Dispatchers.IO) {
                                val check = RootShell.checkRoot()
                                val ok = check.ok && check.stdout.contains("root")
                                withContext(Dispatchers.Main) {
                                    rootOk = ok
                                    rootMessage = if (ok) "Root 已就绪" else check.stderr
                                }
                                if (ok) withContext(Dispatchers.Main) { GuardService.start(context) }
                            }
                        }
                    },
                )
            }

            if (!appsPermGranted) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "应用列表权限未授予：当前经 Root 读取全部应用，授予后可见图标",
                                fontSize = 11.sp,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = {
                                runCatching {
                                    context.startActivity(
                                        Intent(
                                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            Uri.parse("package:${context.packageName}"),
                                        ),
                                    )
                                }
                            }) { Text("去授权", fontSize = 11.sp) }
                            TextButton(onClick = { appListReload.value += 1 }) {
                                Text("刷新", fontSize = 11.sp)
                            }
                        }
                    }
                }
            }

            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            scope.launch(Dispatchers.IO) {
                                val r = RootShell.run(
                                    "cmd appops set ${context.packageName} POST_NOTIFICATIONS allow; " +
                                        "cmd appops set ${context.packageName} START_FOREGROUND allow"
                                )
                                val w = SwitchDriver.applyBatteryWhitelist(context.packageName)
                                withContext(Dispatchers.Main) {
                                    toast = if (w.ok) "已加入省电与后台白名单" else "白名单设置部分失败：${w.combined}"
                                }
                                r
                            }
                            Unit
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("后台保活授权", fontSize = 12.sp) }
                    OutlinedButton(onClick = { batchDialog = true }, modifier = Modifier.weight(1f)) {
                        Text("批量设置", fontSize = 12.sp)
                    }
                }
            }

            item { GlobalSettingsCard(policies, ::commit) }

            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("应用策略", style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.width(8.dp))
                    Text("已启用 ${policies.apps.values.count { it.enabled && it.hasAnySwitch }} 个",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.weight(1f))
                    if (toast.isNotBlank()) Text(toast, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            item {
                OutlinedTextField(value = query, onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                    placeholder = { Text("搜索应用名称或包名") },
                    shape = RoundedCornerShape(14.dp))
            }

            item {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("全部", "已配置", "第三方", "系统").forEachIndexed { idx, label ->
                        FilterChip(selected = filter == idx, onClick = { filter = idx },
                            label = { Text(label, fontSize = 11.sp) })
                    }
                }
            }

            val keyword = query.trim().lowercase()
            val filtered = apps.filter { item ->
                when (filter) {
                    1 -> policies.apps[item.packageName]?.let { it.enabled && it.hasAnySwitch } == true
                    2 -> !item.isSystem
                    3 -> item.isSystem
                    else -> true
                } && (keyword.isEmpty() || item.label.lowercase().contains(keyword) ||
                    item.packageName.lowercase().contains(keyword))
            }

            if (filtered.isEmpty()) {
                item { Text("没有符合条件的应用", modifier = Modifier.padding(vertical = 20.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else {
                items(filtered, key = { it.packageName }) { app ->
                    AppPolicyCard(
                        app = app,
                        policy = policies.apps[app.packageName] ?: AppPolicy(app.packageName),
                        isActiveNow = PolicyEngine.activePackage == app.packageName,
                        onPolicyChange = { next ->
                            commit(policies.copy(apps = policies.apps + (app.packageName to next)))
                        },
                    )
                }
            }

            item {
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                TextButton(onClick = { showLogs = !showLogs }) {
                    Text(if (showLogs) "收起运行日志" else "查看运行日志 (${logs.size})", fontSize = 12.sp)
                }
                if (showLogs) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        logs.takeLast(30).asReversed().forEach { entry ->
                            Text("${entry.time}  ${entry.text}", fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }

    if (batchDialog) {
        BatchDialog(
            apps = apps,
            onDismiss = { batchDialog = false },
            onApply = { scope, location, brightness, rotate, onlyThirdParty, onlyConfigured ->
                scope.launch(Dispatchers.IO) {
                    val updated = LinkedHashMap(policies.apps)
                    apps.filter { app ->
                        (!onlyThirdParty || !app.isSystem) &&
                            (!onlyConfigured || updated[app.packageName]?.enabled == true)
                    }.forEach { app ->
                        val old = updated[app.packageName] ?: AppPolicy(app.packageName)
                        updated[app.packageName] = old.copy(
                            enabled = true,
                            location = location || old.location,
                            autoBrightness = brightness || old.autoBrightness,
                            autoRotate = rotate || old.autoRotate,
                        )
                    }
                    val next = policies.copy(apps = updated)
                    withContext(Dispatchers.Main) {
                        commit(next)
                        batchDialog = false
                        toast = "已批量更新 ${updated.size} 条规则"
                    }
                }
            },
        )
    }
}

@Composable
private fun StatusCard(
    rootOk: Boolean?,
    rootMessage: String,
    serviceRunning: Boolean,
    masterOn: Boolean,
    foregroundLabel: String,
    switches: SwitchState,
    event: String,
    onToggleService: () -> Unit,
) {
    val okColor = Color(0xFF7BF0C0)
    val errColor = Color(0xFFFFA5A5)
    Card(shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (rootOk == true) Icons.Default.CheckCircle else Icons.Default.Warning,
                    contentDescription = null,
                    tint = if (rootOk == true) okColor else errColor,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    when (rootOk) {
                        true -> "Root 已授权"
                        false -> "未检测到 Root"
                        null -> "正在检测 Root…"
                    },
                    fontWeight = FontWeight.Bold,
                    color = if (rootOk == true) okColor else errColor,
                )
                Spacer(Modifier.weight(1f))
                Box(Modifier.clip(RoundedCornerShape(999.dp))
                    .background(if (serviceRunning) Color(0xFF1B4D3E) else MaterialTheme.colorScheme.surfaceVariant)
                    .padding(horizontal = 10.dp, vertical = 4.dp)) {
                    Text(if (serviceRunning) "监控运行中" else "监控已停止", fontSize = 11.sp,
                        color = if (serviceRunning) okColor else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(rootMessage, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(10.dp))
            Button(onClick = onToggleService, modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)) {
                Text(if (serviceRunning) "停止监控" else "启动监控")
            }
            Spacer(Modifier.height(12.dp))
            Text("当前前台: $foregroundLabel", fontSize = 12.sp, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatePill("定位", switches.location)
                StatePill("自动亮度", switches.autoBrightness)
                StatePill("自动旋转", switches.autoRotate)
            }
            Spacer(Modifier.height(8.dp))
            Text(event + if (masterOn) "" else " · 总开关已关闭",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
        }
    }
}

@Composable
private fun StatePill(label: String, on: Boolean) {
    Box(Modifier.clip(RoundedCornerShape(999.dp))
        .background(if (on) Color(0xFF2E7D5B) else MaterialTheme.colorScheme.surfaceVariant)
        .padding(horizontal = 10.dp, vertical = 5.dp)) {
        Text("$label ${if (on) "开" else "关"}", fontSize = 11.sp,
            color = if (on) Color(0xFFB8FFDF) else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun GlobalSettingsCard(policies: Policies, commit: (Policies) -> Unit) {
    Card(shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(vertical = 6.dp, horizontal = 16.dp)) {
            SwitchRow("启用策略", "关闭后不改动任何系统开关", policies.masterEnabled) {
                commit(policies.copy(masterEnabled = it))
            }
            Divider()
            SwitchRow("开机自动启动", "重启后自动恢复监控", policies.startOnBoot) {
                commit(policies.copy(startOnBoot = it))
            }
            Divider()
            SwitchRow("退出后恢复原状态", "离开应用时恢复进入前的开关值（推荐）", policies.restoreOnExit) {
                commit(policies.copy(restoreOnExit = it))
            }
            Divider()
            SwitchRow("退出后强制关闭", "离开时关闭该策略管理的开关，优先于恢复原状态", policies.forceOffOnExit) {
                commit(policies.copy(forceOffOnExit = it))
            }
            Divider()
            SwitchRow("尊重手动修改", "在应用内手动改过的开关，退出时不覆盖", policies.respectManualChange) {
                commit(policies.copy(respectManualChange = it))
            }
            Divider()
            Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                Text("检测间隔", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text("越小响应越快，耗电略增", fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(500L, 700L, 1000L, 1500L).forEach { ms ->
                        FilterChip(selected = policies.pollIntervalMs == ms,
                            onClick = { commit(policies.copy(pollIntervalMs = ms)) },
                            label = { Text("${ms}ms", fontSize = 11.sp) })
                    }
                }
            }
            Divider()
            Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                Text("定位控制方式", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text("ColorOS 若某方式无效可切换", fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("AUTO" to "自动", "CMD" to "cmd", "SETTINGS" to "键值").forEach { (id, label) ->
                        FilterChip(selected = policies.locationMode == id,
                            onClick = { commit(policies.copy(locationMode = id)) },
                            label = { Text(label, fontSize = 11.sp) })
                    }
                }
            }
        }
    }
}

@Composable
private fun Divider() = HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 15.sp)
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun AppPolicyCard(
    app: AppItem,
    policy: AppPolicy,
    isActiveNow: Boolean,
    onPolicyChange: (AppPolicy) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isActiveNow) MaterialTheme.colorScheme.surfaceVariant
            else MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIcon(app.icon)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(app.label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(app.packageName + if (isActiveNow) "  ·  运行中" else "",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Switch(checked = policy.enabled,
                    onCheckedChange = { onPolicyChange(policy.copy(enabled = it)) })
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ToggleChip("定位", policy.location, policy.enabled) {
                    onPolicyChange(policy.copy(location = it, enabled = true))
                }
                ToggleChip("自动亮度", policy.autoBrightness, policy.enabled) {
                    onPolicyChange(policy.copy(autoBrightness = it, enabled = true))
                }
                ToggleChip("自动旋转", policy.autoRotate, policy.enabled) {
                    onPolicyChange(policy.copy(autoRotate = it, enabled = true))
                }
            }
        }
    }
}

@Composable
private fun ToggleChip(label: String, selected: Boolean, parentEnabled: Boolean, onClick: (Boolean) -> Unit) {
    FilterChip(selected = selected, enabled = parentEnabled, onClick = { onClick(!selected) },
        label = { Text(label, fontSize = 11.sp) })
}

@Composable
private fun AppIcon(drawable: Drawable?, size: Dp = 40.dp) {
    val bitmap = remember(drawable) {
        if (drawable == null) null else runCatching {
            val px = 96
            val bmp = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888)
            val d = drawable.constantState?.newDrawable()?.mutate() ?: drawable.mutate()
            d.setBounds(0, 0, px, px)
            d.draw(android.graphics.Canvas(bmp))
            bmp
        }.getOrNull()
    }
    Box(Modifier.size(size).clip(RoundedCornerShape(11.dp))
        .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center) {
        if (bitmap != null) {
            Image(bitmap = bitmap.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize())
        } else {
            Text("·", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun BatchDialog(
    apps: List<AppItem>,
    onDismiss: () -> Unit,
    onApply: (kotlinx.coroutines.CoroutineScope, Boolean, Boolean, Boolean, Boolean, Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var location by remember { mutableStateOf(false) }
    var brightness by remember { mutableStateOf(false) }
    var rotate by remember { mutableStateOf(false) }
    var onlyThirdParty by remember { mutableStateOf(false) }
    var onlyConfigured by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("批量设置") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("为符合范围的应用启用策略，并额外勾选下列开关（保留已有勾选）：", fontSize = 12.sp)
                SwitchRow("进入时开启定位", "", location) { location = it }
                SwitchRow("进入时开启自动亮度", "", brightness) { brightness = it }
                SwitchRow("进入时开启自动旋转", "", rotate) { rotate = it }
                Divider()
                SwitchRow("仅第三方应用", "", onlyThirdParty) { onlyThirdParty = it }
                SwitchRow("仅已配置的应用", "", onlyConfigured) { onlyConfigured = it }
                Text("共 ${apps.size} 个已安装应用", fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            Button(onClick = { onApply(scope, location, brightness, rotate, onlyThirdParty, onlyConfigured) }) {
                Text("应用")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

private fun loadApps(context: Context): List<AppItem> =
    AppListSource.load(context).map {
        AppItem(
            packageName = it.packageName,
            label = it.label,
            icon = it.icon,
            isSystem = it.isSystem,
        )
    }
