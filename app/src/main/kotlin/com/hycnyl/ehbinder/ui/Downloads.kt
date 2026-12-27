package com.hycnyl.ehbinder.ui

import android.content.Intent
import androidx.core.net.toUri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.hycnyl.ehbinder.*
import com.hycnyl.ehbinder.data.*

@Composable
fun Downloads(m: BinderModel, rows: List<ArchiveTask>) {
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val local = rows.filterNot { it.imported }
    val shown = local.filter {
        when (filter) {
            1 -> it.active || it.paused && !it.cancelled
            2 -> it.ready && !it.finished || it.work == Work.REVIEW
            3 -> it.needsAttention || it.problem !in setOf(Problem.NONE,Problem.ALREADY,Problem.ATTACHMENTS,Problem.RECONNECTING,Problem.CHECKING)
            4 -> it.finished || it.ready && !it.auto
            else -> true
        }
    }
    val scroll = rememberLazyListState()
    LaunchedEffect(m.focused, local.size) {
        val index = local.indexOfFirst { it.id == m.focused }
        if (index >= 0) { filter = 0; scroll.scrollToItem(index + 2); m.focused = null }
    }
    Header(t("下载管理","Downloads")) {
        if (local.isNotEmpty()) FilledTonalButton({ m.edit = "" }) {
            Icon(Icons.Rounded.Add,null, Modifier.size(18.dp))
            Text(t("添加","Add"))
        }
    }
    LazyColumn(state = scroll, contentPadding = PaddingValues(bottom = 20.dp),modifier = Modifier.fillMaxSize()) {
        item { AccountRow(m) }
        item {
            if (local.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp,vertical = 8.dp),horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                listOf(t("全部","All"),t("进行中","Active"),t("待处理","Pending"),t("异常","Issues"),t("已完成","Done")).forEachIndexed { i, title ->
                    FilterChip(filter == i,{ filter = i },{ Text(title) })
                }
            }
        }
        if (local.isEmpty()) item {
            val height = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.height
            val compact = with(androidx.compose.ui.platform.LocalDensity.current) {
                val minimumHeight = if (m.account.id != null) 740.dp else 580.dp
                height.toDp() < minimumHeight || fontScale > 1.2f
            }
            val minimum = if (compact) Modifier else Modifier.fillParentMaxHeight(.78f)
            Column(minimum.fillMaxWidth().padding(horizontal = 22.dp,vertical=16.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                BookArt(compact=compact)
                Spacer(Modifier.height(18.dp))
                Text(t("从画廊开始","Start with a gallery"),style = MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(t("从 EhViewer 分享，或在这里添加链接。","Share from EhViewer or add a link here."),
                    textAlign=TextAlign.Center, style = MaterialTheme.typography.bodyMedium,color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(20.dp))
                Button({ m.edit = "" },Modifier.heightIn(min=50.dp)) {
                    Icon(Icons.Rounded.Add,null); Spacer(Modifier.width(6.dp)); Text(t("添加画廊","Add gallery"))
                }
            }
        } else if (shown.isEmpty()) item {
            Text(t("没有符合条件的任务","No matching tasks"),Modifier.fillMaxWidth().padding(32.dp),textAlign = TextAlign.Center)
        }
        items(shown,key = { it.id }) { task -> TaskCard(m,task) }
    }
}

@Composable
fun TaskCard(m: BinderModel, task: ArchiveTask, selected: Boolean? = null, select: (() -> Unit)? = null,
             batchActions: (@Composable RowScope.() -> Unit)? = null) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<Action?>(null) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) {
        if (it != null) m.export(task.id,it)
    }
    val idle = task.lane == Lane.IDLE
    val c = MaterialTheme.colorScheme
    val pick = if (task.order==Order.CONFIRMED && task.problem==Problem.PERMISSION) folderPicker(m) else null
    val actions = buildList {
        if (!task.finished) {
            if (task.order == Order.UNKNOWN && idle) {
                if (task.transfer == Transfer.FAILED && task.encryptedLink != null) add(Action.RETRY_LINK)
                add(Action.RETRY)
                add(Action.REPRICE)
            }
            else if (task.order == Order.REVIEW && idle) add(Action.REPRICE)
            else if (task.paused && idle) add(Action.RESUME)
            else if (task.active) { add(Action.PAUSE); if (idle) add(Action.FIRST) }
            else if (task.work == Work.FAILED || task.transfer == Transfer.FAILED) add(Action.RETRY)
            if (task.canRestartDownload) add(Action.RESTART)
            if (idle && task.ready && task.work == Work.NONE && !task.imported && !task.paused) {
                if (task.metadata == Metadata.READY) add(Action.PROCESS)
                else { add(Action.META); add(Action.PARTIAL) }
            }
            if (!task.cancelled && (task.active || task.paused) && task.order != Order.SUBMITTING) add(Action.CANCEL)
        } else if (task.work == Work.CLEANUP) add(Action.RETRY)
        if (task.safeToRemove) add(Action.HIDE)
        if (task.safeToRemove && !task.imported && !task.active && (task.ready || task.transfer == Transfer.FAILED || task.paused && task.bytes>0) &&
            task.transfer != Transfer.REMOVED) add(Action.DELETE)
    }
    fun invoke(op: Action) {
        menu = false
        if (op in listOf(Action.DELETE, Action.HIDE, Action.CANCEL, Action.PARTIAL, Action.RESTART) || op == Action.REPRICE && task.order == Order.UNKNOWN)
            confirm = op else m.action(task,op)
    }
    Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp,vertical = 5.dp), shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = if (selected == true) c.secondaryContainer else c.surfaceContainerLow)) {
        Column(Modifier.padding(start=14.dp,top=12.dp,end=10.dp,bottom=10.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (selected != null) Checkbox(selected, { select?.invoke() })
                else if (task.cover != null) AsyncImage(task.cover,null,Modifier.size(52.dp,72.dp).clip(MaterialTheme.shapes.medium),contentScale = ContentScale.Crop)
                else BadgeIcon(if (task.remote) Icons.Rounded.CloudQueue else Icons.Rounded.FolderZip)
                Column(Modifier.weight(1f),verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(task.title.ifBlank { task.originalName },style = MaterialTheme.typography.titleSmall, maxLines = 3,overflow = TextOverflow.Ellipsis)
                    Text((if (task.remote) "H@H " else "") + versionLabel(task.version) + " · " + stateLabel(task),
                        style = MaterialTheme.typography.bodySmall, color = if (task.needsAttention) c.error else c.primary)
                }
                Box {
                    Tool(Icons.Rounded.MoreVert,t("任务操作","Task actions")) { menu=true }
                    DropdownMenu(menu,{menu=false}) {
                        if (task.ready && !task.imported && idle) DropdownMenuItem(text = { Text(t("导出原始 ZIP","Export original ZIP")) },
                            onClick = { menu=false; export.launch(task.originalName) })
                        actions.forEach { op -> DropdownMenuItem(text = { Text(label(op,task)) },onClick = { invoke(op) }) }
                        if (actions.isEmpty() && !task.ready) DropdownMenuItem(text = { Text(stateLabel(task)) },onClick = {},enabled = false)
                    }
                }
            }
            val retained = !task.finished && !task.ready && task.transfer != Transfer.REMOVED &&
                !task.imported && !task.remote && task.bytes > 0
            if (task.transfer in listOf(Transfer.RUNNING,Transfer.QUEUED,Transfer.FAILED) || task.ready || retained) {
                val text = bytes(task.bytes) + (if (task.total>0 && !task.ready) " / "+ bytes(task.total) else "") +
                    (if (task.transfer==Transfer.RUNNING && task.problem==Problem.NONE) "  ·  " + bytes(task.speed) + "/s" else "")
                Text(text,style=MaterialTheme.typography.labelMedium,color=c.onSurfaceVariant)
            }
            if (task.active || retained && task.total > 0) {
                val count = if (task.lane == Lane.PROCESS) task.page.toLong() else task.bytes
                val total = if (task.lane == Lane.PROCESS) task.pages.toLong() else task.total
                if (total<=0) LinearProgressIndicator(Modifier.fillMaxWidth())
                else LinearProgressIndicator({ (count.toFloat()/total).coerceIn(0f,1f) }, Modifier.fillMaxWidth())
            }
            val problem = if (task.problem == Problem.NONE && task.metadata == Metadata.FAILED && !task.remote && !task.finished &&
                !task.allowPartial) Problem.METADATA else task.problem
            if (retained && task.paused && !task.cancelled && problem == Problem.NONE && task.transfer == Transfer.QUEUED) {
                Text(t("进度已保存。切换网络前请注意，同一链接最多允许两个 /24 网段。",
                    "Progress saved. Before switching networks, note that each link allows up to two /24 networks."),
                    style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
            }
            if (problem != Problem.NONE && problem !in listOf(Problem.RECONNECTING,Problem.CHECKING)) Text(problemLabel(problem), style = MaterialTheme.typography.bodySmall,
                color = if (task.needsAttention) c.error else c.onSurfaceVariant)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),verticalAlignment = Alignment.CenterVertically) {
                if (task.output != null) FilledTonalButton(onClick = {
                    val open = Intent(Intent.ACTION_VIEW).setDataAndType(task.output.toUri(),"application/vnd.comicbook+zip")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    runCatching { context.startActivity(open) }.onFailure {
                        runCatching { context.startActivity(open.setDataAndType(task.output.toUri(),"application/zip")) }
                            .onFailure { m.notices.tryEmit(Notice.FAILED) }
                    }
                }) { Text(t("查看成品","Open CBZ")) }
                if (batchActions == null && task.work in setOf(Work.REVIEW,Work.FAILED)) {
                    FilledTonalButton({ m.tab=1; m.focused=task.id }) { Text(t("前往处理","Open in Batch")) }
                }
                if (pick!=null) TextButton({ pick(null) }) { Text(t("重新选择目录","Reselect folder")) }
                batchActions?.invoke(this)
                actions.filterNot { it in listOf(Action.HIDE,Action.DELETE,Action.FIRST,Action.CANCEL) }.take(2).forEach { op ->
                    TextButton({invoke(op)}) { Text(label(op,task)) }
                }
            }
        }
    }
    confirm?.let { op ->
        AlertDialog(onDismissRequest = { confirm = null },title = { Text(label(op,task)) },text = {
            Text(when (op) {
                Action.RESTART -> t("删除已保存的 ${bytes(task.bytes)}，使用当前链接从头下载。不会重新申请。要保留进度，请返回并选择续传。","Discard ${bytes(task.bytes)} and start over with this link. No new order will be placed. Go back and resume to keep your progress.")
                Action.DELETE -> t("永久删除本机暂存的原始文件。已导出的文件和成品不受影响。","Permanently delete this staged source. Exports and finished CBZ files stay intact.")
                Action.HIDE -> t("从列表移除并停止任务。保留原包和成品，原包仍可在设置中管理。","Stop and remove from the list. Manage retained ZIPs in Settings. Finished books stay intact.")
                Action.REPRICE -> t("原申请结果仍不确定。重新申请可能再次扣费，建议先核实站点记录。","The previous result is unknown. Check the site first. Submitting again may charge twice.")
                Action.PARTIAL -> t("按已有资料归档。元数据会标为不完整。","Archive using available information and mark metadata as incomplete.")
                else -> t("停止本机任务并保留现有文件。已提交的站点申请无法撤回。","Stop local work and retain files. An order already sent to the site cannot be reversed.")
            })
        }, confirmButton = { TextButton({ confirm=null; m.action(task,op) }) { Text(t("确认","Confirm")) } },
            dismissButton = { TextButton({ confirm=null }) { Text(t("返回","Back")) } })
    }
}
