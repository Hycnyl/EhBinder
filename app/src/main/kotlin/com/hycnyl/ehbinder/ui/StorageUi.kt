package com.hycnyl.ehbinder.ui

import android.app.Activity
import android.content.Intent
import androidx.core.net.toUri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hycnyl.ehbinder.*
import com.hycnyl.ehbinder.archive.*
import com.hycnyl.ehbinder.data.*
import com.hycnyl.ehbinder.site.attempt
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

fun folderLabel(uri: String) = runCatching {
    DocumentsContract.getTreeDocumentId(uri.toUri()).substringAfter(':').ifBlank { uri }
}.getOrDefault(uri)

@Composable
fun folderPicker(m: BinderModel): (String?) -> Unit {
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val task = pending
        pending = null
        val intent=result.data
        if (intent!=null && result.resultCode==Activity.RESULT_OK) intent.data?.let { uri ->
            m.runAction(wake=true,message=Notice.SAVED) {
                val resolver=m.app.contentResolver
                resolver.takeTree(uri,intent.flags)
                val tree=uri.toString()
                val disk=SafLibrary(resolver,tree)
                disk.list(disk.root)
                m.app.settings.change { copy(tree=tree) }
                if (task!=null) m.queue.processor.changeTarget(task,tree)
                for (row in m.app.store.dao.all()) {
                    if (row.id!=task && row.target.isBlank() && row.problem==Problem.PERMISSION &&
                        row.work==Work.FAILED && !row.hidden && !row.paused && row.lane==Lane.IDLE)
                        m.queue.processor.changeTarget(row.id,tree)
                }
            }
        }
    }
    return { id ->
        pending=id
        val request=Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        if (m.prefs.value.tree.isNotBlank()) request.putExtra(DocumentsContract.EXTRA_INITIAL_URI,m.prefs.value.tree.toUri())
        choose.launch(request)
    }
}

@Composable
fun importPicker(m: BinderModel, added: (List<String>) -> Unit): () -> Unit {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val intent=result.data
        if (result.resultCode==Activity.RESULT_OK && intent!=null) {
            val paths = buildSet {
                intent.data?.let(::add)
                intent.clipData?.let { clip -> repeat(clip.itemCount) { i -> clip.getItemAt(i).uri?.let(::add) } }
            }.filter { it.scheme=="content" }
            m.runAction(wake=true) {
                val resolver=m.app.contentResolver
                val selected=mutableListOf<String>()
                val target = m.app.settings.flow.first().tree
                for (uri in paths) {
                    attempt {
                        val permanent=runCatching {
                            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }.isSuccess
                        val info=resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE),null,null,null)?.use {
                            if (it.moveToFirst()) it.getString(0) to (if (it.isNull(1)) -1L else it.getLong(1)) else null
                        }
                        val name = info?.first ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Archive.zip"
                        require(name.substringAfterLast('.').lowercase() in setOf("zip","cbz") || resolver.getType(uri) in
                            setOf("application/zip","application/vnd.comicbook+zip","application/x-cbz"))
                        val result = m.queue.processor.addLocal(uri.toString(),name,info?.second ?: -1L,target)
                        if (result.existing) m.notices.tryEmit(Notice.EXISTS)
                        if (!result.task.finished && !result.task.active) {
                            selected += result.task.id
                            // A transient read grant may expire at process death. Stage
                            // this compressed input while the grant is still available.
                            if (!permanent) m.queue.processor.stageTransient(result.task)
                        }
                    }.onFailure { m.notices.tryEmit(Notice.FAILED) }
                }
                withContext(Dispatchers.Main) { added(selected) }
            }
        }
    }
    return {
        picker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            type="*/*"
            addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        })
    }
}

@Composable
fun DestinationCard(m: BinderModel, prefs: PreferencesState, pick: () -> Unit) {
    val c=MaterialTheme.colorScheme
    var expand by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().background(c.surfaceContainer, MaterialTheme.shapes.extraLarge).padding(6.dp)) {
        Row(Modifier.fillMaxWidth().clickable { pick() }.padding(12.dp), verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            BadgeIcon(Icons.Rounded.FolderOpen)
            Column(Modifier.weight(1f)) {
                Text(if (prefs.tree.isBlank()) t("选择书库目录","Choose library folder") else folderLabel(prefs.tree),
                    style=MaterialTheme.typography.titleMedium,maxLines=2,overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.SemiBold)
                Text(t("直接选择 Mihon 下的 local 文件夹","Select Mihon's local folder itself"), style = MaterialTheme.typography.bodySmall,color=c.onSurfaceVariant)
            }
            Icon(Icons.Rounded.ChevronRight,null)
        }
        HorizontalDivider(Modifier.padding(horizontal=12.dp),color=c.outlineVariant)
        Box {
            Row(Modifier.fillMaxWidth().clickable { expand=true }.padding(horizontal = 14.dp,vertical=12.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(t("输出规范","Output format"),Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
                Text("Mihon CBZ v1",color=c.primary,style=MaterialTheme.typography.labelLarge)
                Icon(Icons.Rounded.ArrowDropDown,null)
            }
            DropdownMenu(expand,{expand=false}) {
                profiles.values.forEach { p ->
                    DropdownMenuItem(text={Text("Mihon CBZ v1")},leadingIcon={ Icon(Icons.Rounded.Check,null) },
                        onClick={m.save { copy(profile=p.id) }; expand=false})
                }
            }
        }
    }
}
