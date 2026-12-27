// Options are grouped by destination as in Revived's ArchiveList (d47ea5ba).
package com.hycnyl.ehbinder.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.hycnyl.ehbinder.BinderModel
import com.hycnyl.ehbinder.data.PreferencesState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hycnyl.ehbinder.site.*

@Composable
fun ReferenceEditor(initial: String, default: Site, action: String, candidate: Long? = null, submit: (GalleryRef) -> Unit) {
    var split by rememberSaveable { mutableStateOf(false) }
    var url by rememberSaveable(initial) { mutableStateOf(initial) }
    val initialRef = GalleryRef.parse(initial)
    var site by rememberSaveable(initial) { mutableStateOf(initialRef?.site ?: default) }
    var gid by rememberSaveable(initial) { mutableStateOf((initialRef?.gid ?: candidate)?.toString().orEmpty()) }
    var token by rememberSaveable(initial) { mutableStateOf(initialRef?.token.orEmpty()) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(!split,{ split = false },{ Text(t("画廊链接","Gallery link")) })
        FilterChip(split,{ split = true },{ Text("GID + Token") })
    }
    val ref = if (split) GalleryRef.of(site, gid, token) else GalleryRef.parse(url)
    if (split) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Site.entries.forEach { s -> FilterChip(s == site, { site = s },{ Text(s.host) }) }
        }
        if (initialRef==null && candidate!=null) Text(
            t("候选 GID 来自文件信息，请核实后再填写 Token。","Check the suggested GID against the gallery before entering a token."),
            style=MaterialTheme.typography.bodySmall)
        OutlinedTextField(gid,{ gid = it.take(20) }, Modifier.fillMaxWidth(), label = { Text("GID") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        OutlinedTextField(token, { token = it.take(16) }, Modifier.fillMaxWidth(), label = { Text("Token") }, singleLine = true)
    } else OutlinedTextField(url, { url = it.take(2048) }, Modifier.fillMaxWidth(), label = { Text(t("完整链接","Full URL")) },
        placeholder = { Text("https://e-hentai.org/g/…") }, maxLines = 4, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
    if (ref == null && (if (split) gid.isNotBlank() && token.isNotBlank() else url.isNotBlank())) {
        Text(t("请检查站点、GID 和 10 位 Token。","Check the site, GID and 10-character token."), color = MaterialTheme.colorScheme.error)
    }
    Button({ ref?.let(submit) }, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = ref != null) { Text(action) }
}

@Composable
fun versionLabel(res: String) = when (res) {
    "org" -> t("原图","Original")
    "local" -> t("本地文件","Local file")
    else -> t("重采样","Resampled")
}

@Composable
fun fee(option: ArchiveOption) = when (option.price) {
    null -> t("价格未知，无法提交","Unknown price · unavailable")
    "FREE" -> t("免费","Free")
    else -> option.cost
}

@Composable
fun AddSheet(m: BinderModel, prefs: PreferencesState,
    order: ((Preview, ArchiveOption, Boolean) -> Unit)? = null) {
    val p = m.preview
    val tasks by m.tasks.collectAsStateWithLifecycle()
    val gid = p?.ref?.gid ?: m.edit?.let { GalleryRef.parse(it)?.gid }
    val existing = tasks.filter { gid != null && it.gid == gid && it.id != m.reapprove && (!it.imported || it.finished) }
    ModalBottomSheet(onDismissRequest = m::closeQuery, sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden,SheetValue.Expanded))) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp)
            .padding(bottom = 20.dp).imePadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (p == null) t("添加画廊","Add gallery") else t("确认归档","Review archive"),
                    Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Tool(Icons.Rounded.Close,t("关闭","Close"),click = m::closeQuery)
            }
            existing.forEach { row ->
                Surface(onClick={m.locate(row)},shape=MaterialTheme.shapes.large,color=MaterialTheme.colorScheme.secondaryContainer) {
                    Row(Modifier.fillMaxWidth().padding(14.dp),verticalAlignment=Alignment.CenterVertically,
                        horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Rounded.Bookmark,null)
                        Column(Modifier.weight(1f)) {
                            Text(t("查看已有任务","View existing task"),style=MaterialTheme.typography.titleSmall)
                            Text(versionLabel(row.version)+"  ·  "+stateLabel(row), style=MaterialTheme.typography.bodySmall)
                        }
                        Icon(Icons.Rounded.ChevronRight,null)
                    }
                }
            }
            when {
                m.querying -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(t("正在查询报价和画廊资料…","Loading prices and gallery details…"))
                }
                p == null -> {
                    if (m.queryError) Text(t("未能获取报价。请核对登录、站点权限和网络后重试。","Prices unavailable. Check sign-in, access and network, then try again."),
                        color = MaterialTheme.colorScheme.error)
                    Text(t("查询只获取站点报价，不会自动申请。","Previewing prices never places an order."),
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    ReferenceEditor(m.edit.orEmpty(), prefs.site, t("查看报价","Preview prices"),submit=m::query)
                    if (m.account.id == null || m.queryError) TextButton(onClick = { m.login = true }) { Text(t("账户与登录","Account and sign-in")) }
                }
                else -> {
                    val prior = tasks.find { it.id==m.reapprove && it.ref==p.ref }
                    var selected by remember(p,prior?.id) {
                        mutableStateOf(if (prior!=null)
                            p.options.firstOrNull { it.res==prior.version && it.isHath==prior.remote && it.price!=null }
                        else p.options.firstOrNull { !it.isHath && (it.res == "org") == prefs.original && it.price != null }
                            ?: p.options.firstOrNull { !it.isHath && it.price != null })
                    }
                    var auto by rememberSaveable(p.ref.gid,prior?.id) { mutableStateOf(prior?.auto ?: prefs.auto) }
                    val option = selected
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        p.metadata.field("thumb")?.takeIf { it.startsWith("https://") }?.let {
                            AsyncImage(it, null, Modifier.size(60.dp,80.dp).clip(MaterialTheme.shapes.medium), contentScale = ContentScale.Crop)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(p.metadata.title(prefs.japanese) ?: "GID ${p.ref.gid}", style = MaterialTheme.typography.titleMedium)
                            Text(p.ref.site.host + "  ·  " + p.ref.gid, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    p.funds?.let {
                        Text(t("可用余额","Available") + "   " + (it.gp ?: "—") + " GP   ·   " + (it.credit ?: "—") + " C",
                            style = MaterialTheme.typography.bodyMedium)
                    }
                    if (p.metadata == null) Text(t("资料暂缺。自动处理将等待资料补全。","Metadata unavailable. Automatic processing will wait for it."))
                    for ((remote,items) in p.options.sortedBy { it.isHath }.groupBy { it.isHath }) {
                        SectionTitle(if (remote) t("H@H · 由绑定客户端接收","H@H · Sent to your linked client") else t("下载 ZIP 到本机","Download ZIP to this device"))
                        for (item in items) {
                            val on = item == selected
                            val enabled = item.price != null
                            Surface(shape = MaterialTheme.shapes.large, color = if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest) {
                                Row(Modifier.fillMaxWidth().selectable(on,enabled = enabled, role = Role.RadioButton, onClick = { selected = item }).padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    RadioButton(on, null, enabled = enabled)
                                    Column(Modifier.weight(1f)) {
                                        Text(if (remote) item.name else versionLabel(item.res) + if (item.res.all(Char::isDigit)) " · ${item.res}px" else "", fontWeight = FontWeight.SemiBold)
                                        Text(item.size, style = MaterialTheme.typography.bodySmall)
                                    }
                                    Text(fee(item), modifier=Modifier.widthIn(max=108.dp), style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    }
                    if (option?.isHath == true) {
                        Text(t("只向远程客户端派单，不在本机生成 CBZ。","This only dispatches to H@H. No local CBZ will be created."))
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(t("下载后自动处理","Process after download"), Modifier.weight(1f))
                            Switch(auto, { auto = it })
                        }
                        if (auto && prefs.tree.isBlank()) Text(t("下载完成后，请选择 Mihon 的 local 目录。","Choose Mihon's local folder before processing."),
                            style = MaterialTheme.typography.bodyMedium)
                    }
                    val match = existing.firstOrNull { row ->
                        row.version == option?.res && row.remote == option.isHath &&
                            (!row.imported || row.target == prefs.tree)
                    }
                    if (match != null) {
                        Button({ m.locate(match) },Modifier.fillMaxWidth()) {
                            Text(t("已有此版本，查看任务","View existing edition"))
                        }
                    } else if (m.account.id == null || m.account.id != p.account) {
                        Button({ m.login = true },Modifier.fillMaxWidth()) { Text(t("登录并重新查价","Sign in and refresh prices")) }
                    } else if (order != null) {
                        Button({ option?.let { order(p,it,auto && !it.isHath) } }, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = option?.price != null) {
                            Text((if (option?.isHath == true) t("确认 H@H 派单","Confirm H@H dispatch") else t("确认下载","Confirm download")) +
                                (option?.let { "  ·  " + fee(it) } ?: ""))
                        }
                    }
                    TextButton({ m.query(p.ref) }) { Text(t("刷新报价","Refresh prices")) }
                }
            }
        }
    }
}
