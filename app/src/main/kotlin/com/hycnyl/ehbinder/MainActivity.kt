package com.hycnyl.ehbinder

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.*
import androidx.activity.viewModels
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hycnyl.ehbinder.ui.*

class MainActivity : AppCompatActivity() {
    private val model by viewModels<BinderModel>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) accept(intent)
        setContent { MainScreen(model) }
    }
    private val connectivity by lazy { getSystemService(android.net.ConnectivityManager::class.java) }
    private val network = object : android.net.ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(n: android.net.Network, caps: android.net.NetworkCapabilities) {
            if (!caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) return
            runOnUiThread {
                if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
                    model.tasks.value.any { it.problem==com.hycnyl.ehbinder.data.Problem.METERED }) model.onForeground()
            }
        }
    }
    override fun onResume() {
        super.onResume()
        model.onForeground()
        runCatching { connectivity.registerDefaultNetworkCallback(network) }
    }
    override fun onPause() {
        runCatching { connectivity.unregisterNetworkCallback(network) }
        super.onPause()
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        accept(intent)
    }
    private fun accept(intent: Intent) {
        if (intent.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            (intent.getStringExtra(Intent.EXTRA_TEXT) ?: intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString())
                ?.let { model.share(it) }
            intent.removeExtra(Intent.EXTRA_TEXT)
        }
    }
}

@Composable
fun MainScreen(m: BinderModel) {
    val prefs by m.prefs.collectAsStateWithLifecycle()
    val rows by m.tasks.collectAsStateWithLifecycle()
    val permission = rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {}
    fun notifications() {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            androidx.core.content.ContextCompat.checkSelfPermission(m.app,android.Manifest.permission.POST_NOTIFICATIONS)
            != android.content.pm.PackageManager.PERMISSION_GRANTED)
            permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }
    BinderTheme(prefs) {
        val web = m.web
        if (web != null) { SiteWeb(m, web); return@BinderTheme }
        val tabs = listOf(t("下载管理","Downloads"),t("批量处理","Batch"),t("设置","Settings"))
        val icons = listOf(Icons.Rounded.Download,Icons.Rounded.CollectionsBookmark,Icons.Rounded.Settings)
        val snackbar = remember { SnackbarHostState() }
        val messages = mapOf(Notice.INVALID to t("无效的画廊链接","Invalid gallery link"),
            Notice.AUTH to t("登录失败，请检查登录信息","Sign-in failed. Check your details."),
            Notice.SAVED to t("已保存书库目录","Library folder saved"),
            Notice.EXPORTED to t("原包已导出并通过校验","Exported and verified"),
            Notice.FAILED to t("操作未完成，请检查文件和授权后重试","Could not complete the action. Check files and permissions."),
            Notice.QUEUED to t("已加入队列","Added to the queue"),
            Notice.STOPPED to t("请回到应用内继续任务","Open the app to resume"),
            Notice.EXISTS to t("任务或成品已存在，未重复申请","Existing task or book found. No new order placed."),
            Notice.SIGNED_OUT to t("已退出登录","Signed out"))
        LaunchedEffect(messages) { m.notices.collect { messages[it]?.let { text -> snackbar.showSnackbar(text) } } }
        Scaffold(snackbarHost = { SnackbarHost(snackbar) }, bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { i, tab ->
                    NavigationBarItem(m.tab == i,{ m.tab = i }, icon = { Icon(icons[i],null) }, label = { Text(tab) })
                }
            }
        }) { pad ->
            Column(Modifier.fillMaxSize().padding(pad)) {
                when (m.tab) {
                    0 -> Downloads(m,rows)
                    1 -> Batch(m,prefs,rows,::notifications)
                    else -> SettingsScreen(m,prefs)
                }
            }
        }
        if (m.login) AccountSheet(m) else if (m.edit != null) AddSheet(m,prefs) { p,option,auto -> notifications(); m.approve(p,option,auto) }
    }
}
