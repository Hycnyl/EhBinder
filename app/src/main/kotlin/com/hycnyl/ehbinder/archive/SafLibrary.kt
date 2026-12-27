package com.hycnyl.ehbinder.archive

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document as Doc
import android.system.Os
import com.hycnyl.ehbinder.data.Problem
import com.hycnyl.ehbinder.engine.*
import java.io.*

fun ContentResolver.takeTree(tree: Uri, flags: Int) {
    val rw = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    guard(tree.scheme == "content" && DocumentsContract.isTreeUri(tree) && flags and rw == rw,Problem.PERMISSION)
    takePersistableUriPermission(tree,flags and rw)
    guard(persistedUriPermissions.any { it.uri == tree && it.isReadPermission && it.isWritePermission },Problem.PERMISSION)
}

class SafLibrary(private val resolver: ContentResolver, rootTree: String) : Library {
    private val tree = rootTree.toUri()
    init {
        guard(rootTree.isNotEmpty() && resolver.persistedUriPermissions.any {
            it.uri == tree && it.isReadPermission && it.isWritePermission
        },Problem.PERMISSION)
    }
    override val root = DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree)).toString()
    private val columns = arrayOf(Doc.COLUMN_DOCUMENT_ID,Doc.COLUMN_DISPLAY_NAME,Doc.COLUMN_MIME_TYPE,Doc.COLUMN_FLAGS,Doc.COLUMN_SIZE)
    private fun documents(uri: Uri): List<Document> = buildList {
        val cursor = resolver.query(uri,columns,null,null,null) ?: throw Halt(Problem.PERMISSION)
        cursor.use {
            while (it.moveToNext()) {
                val link = DocumentsContract.buildDocumentUriUsingTree(tree,it.getString(0))
                add(Document(link.toString(),it.getString(1),it.getString(2)==Doc.MIME_TYPE_DIR,
                    it.getInt(3) and Doc.FLAG_SUPPORTS_RENAME != 0,if (it.isNull(4)) -1 else it.getLong(4)))
            }
        }
    }
    override fun list(parent: String) = documents(DocumentsContract.buildChildDocumentsUriUsingTree(
        tree,DocumentsContract.getDocumentId(parent.toUri())))
    override fun create(parent: String, name: String, directory: Boolean): Document {
        val uri = DocumentsContract.createDocument(resolver,parent.toUri(),
            if (directory) Doc.MIME_TYPE_DIR else "application/octet-stream",name) ?: throw Halt(Problem.STORAGE)
        return documents(uri).singleOrNull() ?: throw Halt(Problem.STORAGE)
    }
    override fun rename(doc: Document, name: String): Document? {
        val uri = DocumentsContract.renameDocument(resolver,doc.uri.toUri(),name) ?: return null
        return documents(uri).singleOrNull()?.copy(uri = uri.toString()) ?: throw Halt(Problem.STORAGE)
    }
    override fun delete(doc: Document) = DocumentsContract.deleteDocument(resolver,doc.uri.toUri())
    override fun read(uri: String) = resolver.openInputStream(uri.toUri()) ?: throw Halt(Problem.PERMISSION)
    override fun write(uri: String) = resolver.openOutputStream(uri.toUri(),"wt") ?: throw Halt(Problem.PERMISSION)
    override fun available(): Long? = runCatching {
        resolver.openFileDescriptor(root.toUri(),"r")?.use {
            val stat = Os.fstatvfs(it.fileDescriptor)
            stat.f_bavail * stat.f_frsize
        }
    }.getOrNull()
}
