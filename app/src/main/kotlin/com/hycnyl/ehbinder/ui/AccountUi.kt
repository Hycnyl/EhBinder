// Adapted from SignInScreen, WebViewSignInScreen and UConfigScreen in Revived d47ea5ba.
package com.hycnyl.ehbinder.ui

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.webkit.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import coil3.compose.AsyncImage
import com.hycnyl.ehbinder.BinderModel
import com.hycnyl.ehbinder.site.*
import kotlinx.coroutines.launch

@Composable
fun AccountRow(m: BinderModel) {
    val a = m.account
    val c = MaterialTheme.colorScheme
    Surface(onClick = { m.login = true }, shape = MaterialTheme.shapes.extraLarge,
        color = c.surfaceContainer, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (a.profile?.avatar?.startsWith("https://") == true) {
                AsyncImage(a.profile.avatar, null, Modifier.size(46.dp).clip(CircleShape), contentScale = ContentScale.Crop)
            } else BadgeIcon(Icons.Rounded.Person)
            Column(Modifier.weight(1f)) {
                Text(a.profile?.displayName ?: if (a.id != null) t("我的账户","My account") else t("登录 E-Hentai", "Sign in to E-Hentai"),
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (a.id == null) Text(t("登录可查看报价、配额和余额","See archive prices, limits and balance"),
                    style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
                else Balance(a)
            }
            if (m.refreshing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else Icon(Icons.Rounded.ChevronRight, null, tint = c.onSurfaceVariant)
        }
    }
}

@Composable
fun Balance(a: Account) {
    val l = a.limits
    val limit = when {
        l == null || l.maximum < 0 -> "—"
        l.maximum == 0 -> "∞"
        else -> "${l.current}/${l.maximum}"
    }
    Text(t("图片 $limit","Images $limit") + "   ·   " + (a.funds?.gp ?: "—") + " GP   ·   " +
        (a.funds?.credit ?: "—") + " C", style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun AccountSheet(m: BinderModel) {
    val scope = rememberCoroutineScope()
    ModalBottomSheet(onDismissRequest = { m.login = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp).padding(bottom = 24.dp).imePadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val a = m.account
            Text(a.profile?.displayName ?: t("E-Hentai 账户", "E-Hentai account"), style = MaterialTheme.typography.headlineSmall)
            if (a.id != null) {
                Balance(a)
                if (m.accountError) Text(t("账户资料未能刷新，请检查网络或重新登录。","Couldn't refresh. Check your connection or sign in again."))
                Button(onClick = m::refresh, enabled = !m.refreshing, modifier = Modifier.fillMaxWidth()) {
                    Text(t("刷新资料", "Refresh account"))
                }
                OutlinedButton(onClick = { m.web = m.prefs.value.site.origin + "/uconfig.php" }, modifier = Modifier.fillMaxWidth()) {
                    Text(t("站点设置","Site settings"))
                }
                TextButton(onClick = m::signOut, enabled = !m.signingIn) { Text(t("退出登录","Sign out")) }
            } else {
                var cookies by remember { mutableStateOf(false) }
                var user by remember { mutableStateOf("") }
                var pass by remember { mutableStateOf("") }
                var extra by remember { mutableStateOf("") }
                Text(t("会话仅用于本应用。密码不会保存。","The session stays in EhBinder. Your password is never saved."),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!cookies, { cookies = false; user = ""; pass = "" }, { Text(t("账户","Account")) })
                    FilterChip(cookies, { cookies = true; user = ""; pass = "" }, { Text("Cookie") })
                }
                OutlinedTextField(user, { user = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(if (cookies) "ipb_member_id" else t("用户名", "Username")) })
                OutlinedTextField(pass, { pass = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(if (cookies) "ipb_pass_hash" else t("密码","Password")) },
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                if (cookies) OutlinedTextField(extra, { extra = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(t("igneous（可选）","igneous (optional)")) }, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                if (m.accountError) Text(t("登录失败，请核对账户或尝试网页登录。","Sign-in failed. Check the details or try web sign-in."), color = MaterialTheme.colorScheme.error)
                Button(onClick = {
                    val n = user.trim()
                    val secret = pass
                    val third = extra
                    val useCookies = cookies
                    m.authenticate { if (useCookies) cookieLogin(n,secret,third) else signIn(n,secret) }
                }, enabled = !m.signingIn && user.isNotBlank() && pass.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                    Text(if (m.signingIn) t("正在登录…","Signing in…") else t("登录","Sign in"))
                }
                OutlinedButton(onClick = { scope.launch { m.app.site.logout(); m.web = LOGIN } },
                    enabled = !m.signingIn, modifier = Modifier.fillMaxWidth()) { Text(t("网页登录","Sign in on the web")) }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SiteWeb(m: BinderModel, url: String) {
    var web by remember { mutableStateOf<WebView?>(null) }
    var failed by remember { mutableStateOf(false) }
    val signing = url == LOGIN
    fun close() { m.app.site.session.flush(); m.web = null }
    BackHandler { if (web?.canGoBack() == true) web?.goBack() else close() }
    Scaffold(topBar = {
        TopAppBar(title = { Text(if (signing) t("网页登录","Web sign-in") else t("站点设置","Site settings")) },
            navigationIcon = { Tool(Icons.AutoMirrored.Rounded.ArrowBack,t("返回","Back")) { close() } },
            actions = { Tool(Icons.Rounded.Refresh,t("刷新","Reload")) { failed = false; web?.reload() } })
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (failed) Text(t("页面无法加载，请检查网络后刷新。","Unable to load. Check your connection and reload."), Modifier.padding(16.dp))
            AndroidView(modifier = Modifier.fillMaxSize(),factory = { context ->
                WebView(context).apply {
                    web = this
                    layoutParams = ViewGroup.LayoutParams(-1,-1)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    settings.builtInZoomControls = true
                    settings.displayZoomControls = false
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                            request.isForMainFrame && !allowedSite(request.url.toString())
                        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                            if (request.isForMainFrame) failed = true
                        }
                        override fun onPageFinished(view: WebView, url: String) {
                            if (signing && allowedSite(url) && m.app.site.account() != null) m.authenticate { finishLogin() }
                        }
                    }
                    loadUrl(url)
                }
            },onRelease = { it.stopLoading(); it.destroy(); web = null; m.app.site.session.flush() })
        }
    }
}
