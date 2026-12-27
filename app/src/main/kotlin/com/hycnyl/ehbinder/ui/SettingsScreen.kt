// Copyright 2026 Hycnyl. SPDX-License-Identifier: GPL-3.0-or-later
package com.hycnyl.ehbinder.ui

import android.content.Intent
import androidx.core.net.toUri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hycnyl.ehbinder.*
import com.hycnyl.ehbinder.data.*
import com.hycnyl.ehbinder.site.Site
import java.io.File
import kotlinx.coroutines.*

@Composable
private fun Group(title: String, contents: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.padding(horizontal=16.dp)) {
        SectionTitle(title)
        Surface(shape=MaterialTheme.shapes.extraLarge,color=MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.fillMaxWidth().padding(vertical=4.dp),content=contents)
        }
    }
}

@Composable
private fun Setting(icon: ImageVector, title: String, subtitle: String = "",
                    onClick: () -> Unit, toggle: Boolean? = null,
                    trailing: @Composable () -> Unit = { Icon(Icons.Rounded.ChevronRight,null) }) {
    val c=MaterialTheme.colorScheme
    val touch=if (toggle==null) Modifier.clickable(onClick=onClick)
        else Modifier.toggleable(toggle,role=Role.Switch,onValueChange={ onClick() })
    Row(Modifier.fillMaxWidth().then(touch).heightIn(min=58.dp).padding(horizontal=16.dp,vertical=10.dp),
        verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(14.dp)) {
        Icon(icon,null,tint=c.primary)
        Column(Modifier.weight(1f)) {
            Text(title,style=MaterialTheme.typography.titleMedium)
            if (subtitle.isNotBlank()) Text(subtitle,style=MaterialTheme.typography.bodySmall,color=c.onSurfaceVariant)
        }
        if (toggle!=null) Switch(checked=toggle,onCheckedChange=null) else trailing()
    }
}

@Composable
private fun <T> Choice(icon: ImageVector, name: String, value: T, options: Map<T,String>, change: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Setting(icon,name,options[value].orEmpty(),{open=true}) {Icon(Icons.Rounded.ArrowDropDown,null)}
        DropdownMenu(open,{ open=false }) {
            options.forEach { (id,label) ->
                DropdownMenuItem(text={Text(label)},onClick={open=false; change(id)},
                    trailingIcon={ if (id==value) Icon(Icons.Rounded.Check,t("已选","Selected")) })
            }
        }
    }
}

@Composable
fun SettingsScreen(m: BinderModel, prefs: PreferencesState) {
    var pane by rememberSaveable { mutableStateOf<String?>(null) }
    val storage=t("暂存管理","Staged files")
    val license=t("开源许可","Open source licenses")
    val app=m.app
    val rows by remember { app.store.dao.observeAll() }.collectAsStateWithLifecycle(emptyList())
    val usage by produceState<Long?>(null,rows.map { listOf(it.id,it.bytes,it.work,it.transfer) }) {
        delay(250)
        value=withContext(Dispatchers.IO) {
            listOfNotNull(app.getExternalFilesDir(null)?.resolve("archives"),File(app.filesDir,"plans"))
                .sumOf { f -> f.walkTopDown().filter { it.isFile }.sumOf { it.length() } }
        }
    }
    val pick=folderPicker(m)
    val list=rememberLazyListState()
    if (pane!=null) {
        BackHandler { pane=null }
        Row(Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=10.dp),verticalAlignment=Alignment.CenterVertically) {
            Tool(Icons.AutoMirrored.Rounded.ArrowBack,t("返回","Back")) { pane=null }
            Text(if (pane=="files") storage else license,style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold)
        }
        if (pane=="files") StagedFiles(m,rows,usage) else LicenseText(m)
        return
    }
    val system=t("跟随系统","System default")
    val language=AppCompatDelegate.getApplicationLocales().get(0)?.language.orEmpty()
    val locales=mapOf("" to system,"zh" to "简体中文","en" to "English")
    val sites=mapOf(Site.E to "E-Hentai",Site.EX to "ExHentai")
    val quota=m.account.limits?.let { if (it.maximum==0) "∞" else if (it.maximum>0) "${it.current} / ${it.maximum}" else "—" }
    Header(t("设置","Settings"))
    LazyColumn(Modifier.fillMaxSize(),state=list,contentPadding=PaddingValues(bottom=28.dp),
        verticalArrangement=Arrangement.spacedBy(6.dp)) {
        item {
            Group(t("常规","General")) {
                Choice(Icons.Rounded.Translate,t("语言","Language"),language,locales) {
                    AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(if(it=="zh") "zh-CN" else it))
                }
                Choice(Icons.Rounded.Contrast,t("外观","Appearance"),prefs.theme,
                    mapOf("system" to system,"light" to t("浅色","Light"),"dark" to t("深色","Dark"))) { m.save { copy(theme=it) } }
                Setting(Icons.Rounded.Palette,t("动态取色","Dynamic color"),
                    if (Build.VERSION.SDK_INT>=31) t("使用壁纸配色","Use wallpaper colors") else t("当前设备使用内置配色","This device uses the built-in palette"),
                    { m.save { copy(dynamic=!dynamic) } },prefs.dynamic)
            }
        }
        item {
            Box(Modifier.padding(start=16.dp)) { SectionTitle("E-Hentai") }
            AccountRow(m)
        }
        item {
            Surface(Modifier.padding(horizontal=16.dp),shape=MaterialTheme.shapes.extraLarge,color=MaterialTheme.colorScheme.surfaceContainerLow) {
                Column {
                    Choice(Icons.Rounded.Public,t("默认站点","Default site"),prefs.site,sites) { m.save { copy(site=it) } }
                    Setting(Icons.Rounded.PhotoLibrary,t("图片配额","Image limits"),quota ?: t("点击刷新","Tap to refresh"),
                        { if (m.account.id==null) m.login=true else m.refresh() }) {
                        if (m.refreshing) CircularProgressIndicator(Modifier.size(20.dp),strokeWidth=2.dp) else Icon(Icons.Rounded.Refresh,null)
                    }
                    Choice(Icons.Rounded.HighQuality,t("默认归档版本","Default archive"),prefs.original,
                        mapOf(true to t("原图","Original"),false to t("重采样","Resampled"))) { m.save { copy(original=it) } }
                    Setting(Icons.Rounded.Tune,t("站点设置","Site settings"),prefs.site.host,
                        { if (m.account.id==null) m.login=true else m.web=prefs.site.origin+"/uconfig.php" })
                }
            }
        }
        item {
            Group(t("下载与处理","Downloads and processing")) {
                Setting(Icons.Rounded.AutoAwesome,t("下载后自动处理","Process after download"),
                    t("资料齐全时自动归档","Archive when metadata is ready"),{m.save {copy(auto=!auto)}},prefs.auto)
                Setting(Icons.Rounded.Wifi,t("仅非计费网络下载","Unmetered downloads only"),
                    onClick={m.save {copy(unmetered=!unmetered)}},toggle=prefs.unmetered)
                Choice(Icons.Rounded.Title,t("首选标题","Preferred title"),prefs.japanese,
                    mapOf(false to t("画廊标题","Gallery title"),true to t("优先日文标题","Japanese when available"))) { m.save {copy(japanese=it)} }
            }
        }
        item { Box(Modifier.padding(horizontal=16.dp)) { DestinationCard(m,prefs){pick(null)} } }
        item {
            Group(t("存储与关于","Storage and about")) {
                Setting(Icons.Rounded.Storage,storage,(usage?.let { bytes(it) } ?: "—") + "  ·  " +
                    t("导出或清理原包","Export or remove source files"),{ pane="files" })
                Setting(Icons.Rounded.Info,"EhBinder " + BuildConfig.VERSION_NAME,t("在 GitHub 查看项目","View project on GitHub"),{
                    runCatching {
                        app.startActivity(Intent(Intent.ACTION_VIEW,"https://github.com/Hycnyl/EhBinder".toUri())
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }.onFailure { m.notices.tryEmit(Notice.FAILED) }
                }) { Icon(Icons.AutoMirrored.Rounded.OpenInNew,null) }
                Setting(Icons.Rounded.Description,license,"GPL-3.0-or-later · Apache-2.0",{ pane="license" })
            }
        }
    }
}

@Composable
private fun StagedFiles(m: BinderModel, rows: List<ArchiveTask>, usage: Long?) {
    var remove by rememberSaveable { mutableStateOf<String?>(null) }
    var exporting by rememberSaveable { mutableStateOf<String?>(null) }
    var cleanExport by rememberSaveable { mutableStateOf(false) }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        exporting?.let { id -> if(uri!=null) m.export(id,uri,cleanExport) }
        exporting=null
        cleanExport=false
    }
    val shown=rows.filter { it.ready || !it.imported && it.transfer!=Transfer.REMOVED && (it.bytes>0 || it.transfer==Transfer.FAILED) }
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        item {
            Text(usage?.let { bytes(it) } ?: "—",style=MaterialTheme.typography.headlineLarge,fontWeight=FontWeight.Bold)
            Text(t("含原包、导入副本与归档计划。卸载会清空暂存。请先导出需要保留的 ZIP。书库成品和外部原件不受影响。",
                "Includes downloads, import copies and archive plans. Uninstalling clears staging. Export ZIPs you want to keep. Your library and external originals are unaffected."),
                style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
            SectionTitle(t("暂存原包和导入副本","Downloads and import copies"))
        }
        if (shown.isEmpty()) item { Text(t("暂无原包","No downloads in staging"),Modifier.padding(10.dp)) }
        items(shown,key={it.id}) { row ->
            Surface(color=MaterialTheme.colorScheme.surfaceContainerLow,shape=MaterialTheme.shapes.large) {
                Column(Modifier.fillMaxWidth().padding(14.dp)) {
                    Text(row.title,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold)
                    Text(bytes(row.bytes)+"   ·   "+(if (row.imported) t("导入副本","Import copy") else stateLabel(row)),
                        style=MaterialTheme.typography.bodySmall)
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        if(row.ready) TextButton({cleanExport=false;exporting=row.id;export.launch(row.originalName)}) { Text(t("导出 ZIP","Export ZIP")) }
                        if(row.hidden) TextButton({
                            m.runAction { m.app.store.edit(row.id) { it.copy(hidden=false) } }
                        }) { Text(t("恢复记录","Restore record")) }
                        if (row.safeToRemove && !row.active) TextButton({remove=row.id}) {
                            Text(if(row.imported) t("清理副本","Remove copy") else t("删除原包","Remove source"),color=MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }
    rows.find { it.id==remove }?.let { item ->
        AlertDialog(onDismissRequest={remove=null},title={Text(if(item.imported) t("清理暂存副本？","Remove staged copy?") else t("永久删除原包？","Delete source permanently?"))},
            text={Text(item.title+"\n\n"+ if(item.imported) t("仅删除暂存副本。若外部原件已移走或修改，请选择导出并清理，校验导出文件后再删除副本。",
                    "Remove only the staged copy. If the original moved or changed, export and remove to verify a new copy first.") else t("仅删除应用暂存的这个 ZIP 和对应的下载片段。此操作无法撤销。",
                "Remove this app's staged ZIP and its partial download. This cannot be undone."))},
            confirmButton={TextButton({remove=null;m.action(item,Action.DELETE)}){Text(t("删除","Delete"))}},
            dismissButton={
                if(item.imported) TextButton({
                    remove=null
                    cleanExport=true
                    exporting=item.id
                    export.launch(item.originalName)
                }) { Text(t("导出并清理","Export and remove")) }
                TextButton({remove=null}){Text(t("取消","Cancel"))}
            })
    }
}

@Composable
private fun LicenseText(m: BinderModel) {
    var section by rememberSaveable { mutableIntStateOf(0) }
    val names=listOf("NOTICE","LICENSE","LICENSE-APACHE")
    val labels=listOf(t("来源","Sources"),"GPL 3","Apache 2")
    val paragraphs by produceState(emptyList<String>(),section) {
        value=withContext(Dispatchers.IO) {
            m.app.assets.open(names[section]).bufferedReader().use { it.readText() }.split("\n\n")
        }
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=16.dp),
        horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        labels.forEachIndexed { i,s -> FilterChip(i==section,{ section=i },label={Text(s)}) }
    }
    key(section) {
        LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            items(paragraphs) { Text(it,style=MaterialTheme.typography.bodySmall) }
        }
    }
}
