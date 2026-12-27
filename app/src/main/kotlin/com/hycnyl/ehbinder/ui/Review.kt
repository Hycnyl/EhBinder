package com.hycnyl.ehbinder.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hycnyl.ehbinder.*
import com.hycnyl.ehbinder.archive.*
import com.hycnyl.ehbinder.data.ArchiveTask
import com.hycnyl.ehbinder.site.attempt
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.*

@Composable
private fun reason(issue: Issue) = when(issue) {
    Issue.AMBIGUOUS -> t("排序依据不唯一","Ambiguous order")
    Issue.GAPS -> t("原名编号不连续","Gaps in filenames")
    Issue.COUNT -> t("页数不符","Page count mismatch")
    Issue.DUPLICATE_NUMBER -> t("编号重复","Duplicate numbers")
    Issue.METADATA -> t("资料不完整","Incomplete metadata")
    Issue.CONFLICT -> t("包内资料冲突，请核对标题和来源","Conflicting details. Check title and source")
    Issue.EXTRA -> t("额外附件不写入书本","Other attachments will be left out")
    Issue.UNKNOWN_METADATA -> t("元数据版本未知","Unrecognized metadata")
}

private val decoders = Dispatchers.IO.limitedParallelism(2)
@Composable
private fun Thumb(file: File, page: Page) {
    val image by produceState<ImageBitmap?>(null,file,page.entry) {
        value = withContext(decoders) {
            attempt {
                ZipFile(file).use { zip ->
                    val e=checkNotNull(zip.getEntry(page.entry))
                    val opts=BitmapFactory.Options().apply { inJustDecodeBounds=true }
                    zip.getInputStream(e).use { BitmapFactory.decodeStream(it,null,opts) }
                    if (opts.outWidth <= 0 || opts.outHeight <= 0) return@use null
                    opts.inJustDecodeBounds=false
                    opts.inSampleSize=1
                    while (maxOf(opts.outWidth,opts.outHeight)/opts.inSampleSize > 400) opts.inSampleSize *= 2
                    zip.getInputStream(e).use { BitmapFactory.decodeStream(it,null,opts)?.asImageBitmap() }
                }
            }.getOrNull()
        }
    }
    val modifier=Modifier.fillMaxWidth().aspectRatio(.78f).clip(MaterialTheme.shapes.medium)
    image?.let { Image(it,null,modifier,contentScale=ContentScale.Fit) }
        ?: Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest),contentAlignment=Alignment.Center) {
            Icon(Icons.Rounded.Image,null)
        }
}

@Composable
fun Review(m: BinderModel,task: ArchiveTask,close: () -> Unit) {
    val loaded by produceState<Result<ArchivePlan>?>(null,task.id) {
        value=attempt { checkNotNull(m.queue.processor.plan(task.id)) }
    }
    val plan=loaded?.getOrNull()
    Header(t("校对页序","Review pages")) {
        Tool(Icons.AutoMirrored.Rounded.ArrowBack,t("返回","Back"),click=close)
    }
    if (plan==null) {
        if (loaded==null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else Text(t("无法读取计划，请检查原包。","Cannot load the plan. Check the source."),Modifier.padding(18.dp))
        return
    }
    val file = remember(task.id) { m.queue.source(task.id) }
    val order = remember(plan) { plan.order.toMutableStateList() }
    var title by rememberSaveable(task.id) { mutableStateOf(plan.title) }
    var sparse by rememberSaveable(task.id) { mutableStateOf(plan.siteNumbers.isNotEmpty()) }
    var numbers by rememberSaveable(task.id) { mutableStateOf(
        (plan.siteNumbers.ifEmpty { plan.automatic.mapNotNull { it.number } }).joinToString(",")
    ) }
    val explicit = if (sparse) numbers.split(',','，',' ', '\n').filter { it.isNotBlank() }.map { it.trim().toIntOrNull() ?: -1 } else emptyList()
    val valid = !sparse || explicit.size==order.size && explicit.all { it in 1..99_999_999 } &&
        explicit.zipWithNext().all { (x,y) -> y>x } && (plan.declared==null || explicit.last()<=plan.declared!!)
    val grid=rememberLazyGridState()
    val scope=rememberCoroutineScope()
    var dragged by remember { mutableStateOf<Int?>(null) }
    val c=MaterialTheme.colorScheme
    fun move(index:Int,to:Int) {
        if (index in order.indices && to in order.indices && index!=to) order.add(to,order.removeAt(index))
    }

    LazyVerticalGrid(GridCells.Adaptive(136.dp),state=grid,modifier=Modifier.fillMaxSize().pointerInput(plan) {
        var position=Offset.Zero
        fun at(offset:Offset) = grid.layoutInfo.visibleItemsInfo.firstOrNull { cell ->
            cell.key is Int && offset.x >= cell.offset.x && offset.x < cell.offset.x+cell.size.width &&
                offset.y >= cell.offset.y && offset.y < cell.offset.y+cell.size.height
        }?.key as? Int
        detectDragGesturesAfterLongPress(
            onDragStart = { position=it;dragged=at(it) },
            onDragEnd = { dragged=null }, onDragCancel = { dragged=null },
            onDrag = {change,delta ->
                val selected=dragged
                if (selected!=null) {
                    change.consume()
                    position+=delta
                    val over=at(position)
                    if (over!=null && over!=selected) move(order.indexOf(selected),order.indexOf(over))
                    val edge=60.dp.toPx()
                    if (position.y<edge || position.y>size.height-edge)
                        scope.launch { grid.scrollBy(if(position.y<edge) -24f else 24f) }
                }
            }
        )
    },contentPadding=PaddingValues(horizontal=16.dp,vertical=8.dp),
        horizontalArrangement=Arrangement.spacedBy(10.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        item(key="header",span={GridItemSpan(maxLineSpan)}) {
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(plan.issues.map { reason(it) }.joinToString(" · "),color=c.error,style=MaterialTheme.typography.labelLarge)
                val count=plan.order.size
                Text(t("实际 $count 页","$count pages") + (plan.declared?.let { t(" · 声明 $it 页"," · $it declared") } ?: "") +
                    (plan.gid?.let { " · GID $it" } ?: ""),style=MaterialTheme.typography.titleMedium)
                if (Issue.CONFLICT in plan.issues) {
                    if (plan.conflicts.isNotEmpty()) Text(plan.conflicts.joinToString("\n"),style=MaterialTheme.typography.bodySmall)
                    val chosen=plan.ref?.url ?: plan.gid?.let { "GID $it" } ?: t("本地文件","Local file")
                    Text(t("确认后使用 $chosen","Confirm to use $chosen"),style=MaterialTheme.typography.labelLarge)
                }
                if (plan.extras.isNotEmpty()) Text(plan.extras.take(4).joinToString(),maxLines=3,overflow=TextOverflow.Ellipsis)
                if (plan.retain && !task.imported) Text(t("处理后将保留原包。","The downloaded source will be retained."))
                OutlinedTextField(title,{title=it},Modifier.fillMaxWidth(), label={ Text(t("书名","Book title")) })
                if (Issue.GAPS in plan.issues || Issue.COUNT in plan.issues || Issue.DUPLICATE_NUMBER in plan.issues) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text(t("已核实缺页，保留站点页码","Confirmed missing pages · retain site numbers"),Modifier.weight(1f))
                        Switch(sparse,{sparse=it})
                    }
                    if (sparse) OutlinedTextField(numbers,{numbers=it},Modifier.fillMaxWidth(),
                        isError=!valid, label={Text(t("递增页码，逗号分隔","Increasing numbers, comma-separated"))},
                        supportingText={Text(t("例 1,2,5。未核实时请使用连续编号。","Example 1,2,5. Leave off if uncertain."))})
                }
                Text(t("长按图片拖动排序，或用下方箭头移至首尾。","Hold and drag to reorder, or use the arrows to move to either end."),
                    style=MaterialTheme.typography.bodySmall,color=c.onSurfaceVariant)
                TextButton({
                    order.clear();order.addAll(plan.automatic.indices)
                    sparse=plan.siteNumbers.isNotEmpty()
                    numbers=plan.siteNumbers.ifEmpty { plan.automatic.mapNotNull { it.number } }.joinToString(",")
                }) { Text(t("恢复自动顺序","Reset order")) }
            }
        }
        itemsIndexed(order,key={_,id->id}) { index,which ->
            val page = plan.automatic[which]
            Surface(shape=MaterialTheme.shapes.large,color=if(dragged==which) c.primaryContainer else c.surfaceContainer,
                modifier=Modifier.animateItem()) {
                Column(Modifier.padding(8.dp)) {
                    Thumb(file,page)
                    Text(t("第 ${explicit.getOrNull(index) ?: index+1} 页","Page ${explicit.getOrNull(index) ?: index+1}"),
                        style=MaterialTheme.typography.labelLarge,fontWeight=FontWeight.Bold,modifier=Modifier.padding(top=6.dp))
                    Text(page.entry,style=MaterialTheme.typography.bodySmall,maxLines=3,overflow=TextOverflow.Ellipsis)
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                        Tool(Icons.Rounded.VerticalAlignTop,t("移至最前","Move to first"),index>0) { move(index,0) }
                        Tool(Icons.Rounded.VerticalAlignBottom,t("移至最后","Move to last"),index<order.lastIndex) { move(index,order.lastIndex) }
                    }
                }
            }
        }
        item(key="confirm",span={GridItemSpan(maxLineSpan)}) {
            Button(onClick={
                val copy=order.toList()
                m.runAction(wake=true){m.queue.processor.approve(task.id,copy,explicit,title)}
                close()
            },enabled=valid && title.isNotBlank(),modifier=Modifier.fillMaxWidth().padding(bottom=24.dp).heightIn(min=52.dp)) {
                Text(if (plan.complete) t("确认页序并归档","Confirm order and archive") else t("按当前资料确认归档","Archive with current details"))
            }
        }
    }
}
