package com.contextguard.ui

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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.contextguard.core.ConfigBus
import com.contextguard.model.AppPolicy
import com.contextguard.model.Policies
import com.contextguard.model.RuntimeStatus
import com.contextguard.model.SwitchState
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
        }
        if (!AppListSource.isInstalledAppsGranted(this)) {
            runCatching {
                requestInstalledApps.launch(AppListSource.CN_INSTALLED_APPS_PERMISSION)
            }
        }
        setContent {
            val dark = androidx.compose.foundation.isSystemInDarkTheme()
            MaterialTheme(colorScheme = if (dark) darkColors else lightColors) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    GuardScreen()
                }
            }
        }
    }
}

private val darkColors = darkColorScheme(
    primary = Color(0xFF8CA6FF),
    onPrimary = Color(0xFF101731),
    secondary = Color(0xFFB0BEC5),
    surface = Color(0xFF161B26),
    surfaceVariant = Color(0xFF222A3A),
    background = Color(0xFF0F131C),
)

private val lightColors = lightColorScheme(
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

    var active by remember { mutableStateOf(false) }
    var policies by remember {
        mutableStateOf(Policies.fromJsonString(PrefsStore.load(context)))
    }
    var status by remember { mutableStateOf(RuntimeStatus()) }
    var apps by remember { mutableStateOf<List<AppItem>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var onlyConfigured by remember { mutableStateOf(false) }
    var includeSystem by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf("") }
    var appsPermGranted by remember { mutableStateOf(true) }
    val reload by appListReload.collectAsState()

    fun commit(next: Policies) {
        policies = next
        val json = next.toJsonString()
        PrefsStore.save(context, json)
        scope.launch(Dispatchers.IO) {
            val ok = ConfigBus.pushPolicies(json)
            withContext(Dispatchers.Main) {
                hint = if (ok) "配置已生效" else "已保存，约 2 秒内生效"
            }
        }
    }

    LaunchedEffect(reload) {
        appsPermGranted = AppListSource.isInstalledAppsGranted(context)
        apps = withContext(Dispatchers.Default) { loadApps(context) }
    }

    LaunchedEffect(Unit) {
        val localCache = PrefsStore.load(context)
        val remotePolicies = withContext(Dispatchers.IO) { ConfigBus.pullPolicies() }
        if (remotePolicies != null) {
            val remote = Policies.fromJsonString(remotePolicies)
            if (remote.apps.isEmpty() && !localCache.isNullOrBlank()) {
                ConfigBus.pushPolicies(localCache)
            } else {
                PrefsStore.save(context, remotePolicies)
                policies = remote
            }
        }
        while (true) {
            val isActive = withContext(Dispatchers.IO) { ConfigBus.isModuleActive(context) }
            active = isActive
            val st = withContext(Dispatchers.IO) { ConfigBus.pullStatus() }
            status = if (st != null) {
                RuntimeStatus.fromJsonString(st)
            } else {
                RuntimeStatus(current = ConfigBus.readCurrentSwitches(context))
            }
            delay(1200)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("场景开关", fontWeight = FontWeight.Bold)
                        Text(
                            "按应用自动管理定位 / 自动亮度 / 自动旋转",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            )
        },
    ) { pad ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 40.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                StatusCard(active, status, policies.masterEnabled)
            }

            item {
                GlobalSettingsCard(policies, ::commit)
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "应用策略",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "已配置 ${policies.apps.values.count { it.enabled && it.hasAnySwitch }} 个",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.weight(1f))
                    if (hint.isNotBlank()) {
                        Text(hint, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }

            item {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("搜索应用名称或包名") },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    shape = RoundedCornerShape(14.dp),
                )
            }

            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = onlyConfigured,
                        onClick = { onlyConfigured = !onlyConfigured },
                        label = { Text("仅看已配置") },
                    )
                    FilterChip(
                        selected = includeSystem,
                        onClick = { includeSystem = !includeSystem },
                        label = { Text("显示系统应用") },
                    )
                }
            }

            val keyword = query.trim().lowercase()
            val filtered = apps.filter { item ->
                (includeSystem || !item.isSystem) &&
                    (keyword.isEmpty() ||
                        item.label.lowercase().contains(keyword) ||
                        item.packageName.lowercase().contains(keyword)) &&
                    (!onlyConfigured ||
                        policies.apps[item.packageName]?.let { it.enabled && it.hasAnySwitch } == true)
            }

            if (filtered.isEmpty()) {
                item {
                    Text(
                        "没有符合条件的的应用",
                        modifier = Modifier.padding(vertical = 24.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                items(filtered, key = { it.packageName }) { app ->
                    AppPolicyCard(
                        app = app,
                        policy = policies.apps[app.packageName] ?: AppPolicy(app.packageName),
                        isActiveNow = status.activePackage == app.packageName,
                        onPolicyChange = { next ->
                            commit(policies.copy(apps = policies.apps + (app.packageName to next)))
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusCard(active: Boolean, status: RuntimeStatus, masterOn: Boolean) {
    val bg = if (active) Color(0xFF1B4D3E) else Color(0xFF5A2323)
    val fg = if (active) Color(0xFF7BF0C0) else Color(0xFFFFA5A5)
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (active) Icons.Default.CheckCircle else Icons.Default.Warning,
                    contentDescription = null,
                    tint = fg,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (active) "模块已激活" else "模块未激活",
                    fontWeight = FontWeight.Bold,
                    color = fg,
                )
                Spacer(Modifier.weight(1f))
                Box(
                    Modifier.clip(RoundedCornerShape(999.dp)).background(bg).padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        if (masterOn) "总开关：开" else "总开关：关",
                        fontSize = 11.sp,
                        color = fg,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            if (!active) {
                Text(
                    "请在 LSPosed 中启用本模块、勾选「系统框架 (android)」作用域，然后重启手机。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 18.sp,
                )
            } else {
                val cur = status.current
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatePill("定位", cur?.location)
                    StatePill("自动亮度", cur?.autoBrightness)
                    StatePill("自动旋转", cur?.autoRotate)
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    status.lastEvent.ifBlank { "等待前台应用切换事件…" },
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun StatePill(label: String, on: Boolean?) {
    val color = when (on) {
        true -> Color(0xFF2E7D5B)
        false -> MaterialTheme.colorScheme.surfaceVariant
        null -> MaterialTheme.colorScheme.surfaceVariant
    }
    val textColor = when (on) {
        true -> Color(0xFFB8FFDF)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Box(Modifier.clip(RoundedCornerShape(999.dp)).background(color).padding(horizontal = 10.dp, vertical = 5.dp)) {
        Text("$label ${if (on == true) "开" else "关"}", fontSize = 11.sp, color = textColor)
    }
}

@Composable
private fun GlobalSettingsCard(policies: Policies, commit: (Policies) -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(Modifier.padding(vertical = 6.dp, horizontal = 16.dp)) {
            SwitchRow("启用模块", "关闭后不改动任何系统开关", policies.masterEnabled) {
                commit(policies.copy(masterEnabled = it))
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
            SwitchRow("退出后恢复原状态", "离开应用时恢复进入前的开关值（推荐）", policies.restoreOnExit) {
                commit(policies.copy(restoreOnExit = it))
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
            SwitchRow("退出后强制关闭", "离开应用时关闭该策略管理的开关，优先于恢复原状态", policies.forceOffOnExit) {
                commit(policies.copy(forceOffOnExit = it))
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
            SwitchRow("尊重手动修改", "在应用内手动改过的开关，退出时不覆盖", policies.respectManualChange) {
                commit(policies.copy(respectManualChange = it))
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
            SwitchRow("记录调试日志", "写入 Logcat: ContextGuard", policies.logEnabled) {
                commit(policies.copy(logEnabled = it))
            }
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(
                subtitle,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 15.sp,
            )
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
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isActiveNow) MaterialTheme.colorScheme.surfaceVariant
            else MaterialTheme.colorScheme.surface,
        ),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIcon(app.icon)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        app.label,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        app.packageName + if (isActiveNow) "  ·  运行中" else "",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Switch(
                    checked = policy.enabled,
                    onCheckedChange = { onPolicyChange(policy.copy(enabled = it)) },
                )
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
    FilterChip(
        selected = selected,
        enabled = parentEnabled,
        onClick = { onClick(!selected) },
        label = { Text(label, fontSize = 11.sp) },
    )
}

@Composable
private fun AppIcon(drawable: Drawable?, size: androidx.compose.ui.unit.Dp = 40.dp) {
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
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(11.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            androidx.compose.foundation.Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text("·", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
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
