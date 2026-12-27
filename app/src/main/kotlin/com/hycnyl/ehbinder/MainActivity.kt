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
    BinderTheme(prefs) {
        val web = m.web
        if (web != null) { SiteWeb(m, web); return@BinderTheme }
        val tabs = listOf(t("下载管理","Downloads"),t("批量处理","Batch"),t("设置","Settings"))
        val icons = listOf(Icons.Rounded.Download,Icons.Rounded.CollectionsBookmark,Icons.Rounded.Settings)
        val snackbar = remember { SnackbarHostState() }
        val messages = mapOf(Notice.INVALID to t("无效的画廊链接","Invalid gallery link"),
            Notice.AUTH to t("登录失败，请检查登录信息","Sign-in failed. Check your details."),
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
                Header(tabs[m.tab])
                AccountRow(m)
                Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    BookArt()
                    Spacer(Modifier.height(20.dp))
                    Text(t("从画廊开始","Start with a gallery"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(16.dp))
                    Button({ m.edit = "" }) { Icon(Icons.Rounded.Add, null); Text(t("添加画廊","Add gallery")) }
                }
            }
        }
        if (m.login) AccountSheet(m) else if (m.edit != null) AddSheet(m,prefs)
    }
}
