package com.hycnyl.ehbinder.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.hycnyl.ehbinder.*
import com.hycnyl.ehbinder.data.*
import kotlinx.coroutines.flow.first

@Composable
fun Batch(m: BinderModel, prefs: PreferencesState, tasks: List<ArchiveTask>, notifications: () -> Unit) {
    val rows = tasks.filter { it.imported || it.ready || it.work != Work.NONE }
    var selected by rememberSaveable { mutableStateOf(listOf<String>()) }
    var attach by rememberSaveable { mutableStateOf<String?>(null) }
    var rename by rememberSaveable { mutableStateOf<String?>(null) }
    var review by rememberSaveable { mutableStateOf<String?>(null) }
    val pick = folderPicker(m)
    val import = importPicker(m) { selected=it }
    val chosen = rows.filter { it.id in selected }
    val pending=rows.filterNot { it.finished }
    val scope = if (selected.isEmpty()) pending else chosen
    val runnable=scope.filter { !it.finished && !it.active && it.lane == Lane.IDLE &&
        it.work !in setOf(Work.REVIEW,Work.FAILED) && (it.imported || it.metadata == Metadata.READY || it.allowPartial) }
    val retryable=scope.filter { it.lane==Lane.IDLE && it.work in setOf(Work.FAILED,Work.CLEANUP) }
    val active=scope.filter { it.active && (it.lane==Lane.PROCESS || it.work==Work.QUEUED) }
    val selectedAll = rows.isNotEmpty() && rows.all { it.id in selected }
    val scroll = rememberLazyListState()
    val reviewTask=rows.find { it.id==review }
    if (reviewTask != null) {
        BackHandler { review=null }
        Review(m,reviewTask) { review=null }
        return
    }
    LaunchedEffect(m.focused,rows.size) {
        val i=rows.indexOfFirst { it.id==m.focused }
        if(i>=0) { scroll.scrollToItem(i+2); m.focused=null }
    }
    BackHandler(enabled = selected.isNotEmpty()) { selected=emptyList() }
    Header(t("批量处理",if (rows.isEmpty()) "Batch processing" else "Batch")) {
        if (rows.isNotEmpty()) FilledTonalButton(import) {
            Icon(Icons.Rounded.Add,null,Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text(t("导入","Import"))
        }
    }
    LazyColumn(state=scroll,modifier=Modifier.fillMaxSize(),contentPadding=PaddingValues(bottom=22.dp)) {
        item {
            Column(Modifier.padding(horizontal=16.dp)) {
                DestinationCard(m,prefs){pick(null)}
                val estimate = pending.sumOf { it.total.coerceAtLeast(0) }
                Row(Modifier.fillMaxWidth().padding(start = 4.dp,top = 12.dp,bottom = 8.dp),verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (selected.isEmpty()) t("待处理 ${pending.size} 本","${pending.size} pending") else t("已选 ${chosen.size} 本","${chosen.size} selected"),
                            style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold)
                        if (pending.isNotEmpty()) Text(t("已知原包大小","Known source size") + "  " + bytes(estimate),
                            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (rows.isNotEmpty()) TextButton({selected=if(selectedAll) emptyList() else rows.map { it.id }}) {
                        Text(if(selectedAll) t("取消全选","Clear all") else t("全选","Select all"))
                    }
                }
            }
        }
        item {
            if (rows.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=16.dp,vertical=4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick={
                    notifications()
                    m.runAction(wake = true) { runnable.forEach { m.queue.startWork(it.id) } }
                    selected=emptyList()
                }, enabled=runnable.isNotEmpty()) { Text(t("开始","Start")) }
                FilledTonalButton(onClick = {
                    m.runAction { active.forEach { m.queue.pause(it.id) } }
                },enabled=active.isNotEmpty()) { Text(t("暂停","Pause")) }
                OutlinedButton(onClick = {
                    notifications()
                    m.runAction(wake=true) { retryable.forEach { m.queue.retry(it.id) } }
                },enabled=retryable.isNotEmpty()) { Text(t("重试","Retry")) }
            }
        }
        if (rows.isEmpty()) item {
            Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=12.dp),
                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
                val height = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.height
                val compact = with(androidx.compose.ui.platform.LocalDensity.current) { height.toDp() < 730.dp }
                BookArt(true, compact)
                Spacer(Modifier.height(12.dp))
                Text(t("整理本地画廊","Organize local galleries"),fontWeight=FontWeight.Bold,style=MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(6.dp))
                Text(t("离线导入 ZIP 或 CBZ，保留外部原件。","Import ZIPs or CBZs offline. Originals stay intact."),
                    style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant,textAlign=TextAlign.Center)
                Spacer(Modifier.height(16.dp))
                Button(import) { Text(t("选择文件","Choose files")) }
            }
        }
        items(rows,key={it.id}) { item ->
            TaskCard(m,item,item.id in selected, {
                selected=if(item.id in selected) selected-item.id else selected+item.id
            }) {
                val idle = item.lane==Lane.IDLE && !item.finished && !item.active
                if (idle && item.work==Work.REVIEW) FilledTonalButton({ review=item.id }) { Text(t("校对","Review")) }
                if (idle && item.problem in setOf(Problem.PERMISSION,Problem.STORAGE,Problem.NO_SPACE))
                    TextButton({pick(item.id)}) { Text(t("重新选择目录","Reselect folder")) }
                if (idle && item.problem==Problem.CONFLICT)
                    TextButton({rename=item.id}) { Text(t("更名","Rename")) }
                if (idle && item.imported && item.work in setOf(Work.NONE,Work.REVIEW) && item.metadata!=Metadata.READY)
                    TextButton({attach=item.id}) { Text(t("补充画廊","Link gallery")) }
                if (idle && item.imported && item.work==Work.NONE && !item.paused)
                    TextButton({ notifications(); m.runAction(wake=true){m.queue.startWork(item.id)} }) { Text(t("开始","Start")) }
            }
        }
    }
    rows.find { it.id==attach }?.let { task ->
        ModalBottomSheet({attach=null},sheetState=rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden,SheetValue.Expanded))) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal=22.dp).padding(bottom=28.dp).imePadding(), verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Text(t("补充画廊资料","Link gallery metadata"),style=MaterialTheme.typography.titleLarge)
                Text(t("只查询资料，不申请下载。请核对画廊身份。","Check the gallery identity. This fetches metadata only."))
                val candidate = task.gid ?: Regex("""^([1-9][0-9]{0,17})(?:[-_. ]|$)""")
                    .find(task.originalName)?.groupValues?.get(1)?.toLongOrNull()
                ReferenceEditor(task.ref?.url.orEmpty(),prefs.site,t("确认联网补全","Fetch metadata"),candidate) { ref ->
                    attach=null
                    notifications()
                    m.runAction(wake=true) { m.queue.attach(task.id,ref) }
                }
            }
        }
    }
    rows.find { it.id==rename }?.let { task ->
        var name by rememberSaveable { mutableStateOf(task.nameOverride.ifBlank { task.title }) }
        AlertDialog(onDismissRequest={rename=null},title={Text(t("使用新目录名","Choose a new folder name"))},
            text={ OutlinedTextField(name,{name=it.take(160)},label={Text(t("名称","Name"))}) },
            confirmButton={ TextButton(enabled=name.isNotBlank(),onClick={
                rename=null
                m.runAction(wake=true) { m.queue.processor.changeTarget(task.id,task.target.ifBlank { m.app.settings.flow.first().tree },name) }
            }) {Text(t("重试","Retry"))} },
            dismissButton={TextButton({rename=null}){Text(t("取消","Cancel"))}})
    }
}
