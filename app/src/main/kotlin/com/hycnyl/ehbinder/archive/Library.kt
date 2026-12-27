package com.hycnyl.ehbinder.archive

import com.hycnyl.ehbinder.data.*
import com.hycnyl.ehbinder.engine.*
import com.hycnyl.ehbinder.site.*
import java.io.*
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

data class Document(val uri: String, val name: String, val directory: Boolean, val rename: Boolean = false, val bytes: Long = -1)
interface Library {
    val root: String
    fun list(parent: String): List<Document>
    fun create(parent: String, name: String, directory: Boolean): Document
    fun rename(doc: Document, name: String): Document?
    fun delete(doc: Document): Boolean
    fun read(uri: String): InputStream
    fun write(uri: String): OutputStream
    fun available(): Long?
}

data class Placement(val path: Destination, val existing: Document? = null, val folder: String? = null)

/** Checking an already existing library never gives permission to replace a file. */
fun Library.findDestination(
    plan: ArchivePlan, profile: ArchiveProfile, nameOverride: String, checkpoint: () -> Unit,
): Placement {
    val rootEntries = list(root)
    val primary = profile.destination(plan,name=nameOverride)
    val gid = plan.gid
    if (gid == null) {
        guard(rootEntries.none { it.name.equals(primary.directory,true) },Problem.CONFLICT)
        return Placement(primary)
    }
    var hasOtherVersion = false
    for (dir in rootEntries.filter { it.directory && it.name.startsWith("$gid-") }) {
        checkpoint()
        val doc = list(dir.uri).firstOrNull { it.name.equals(primary.filename,true) && !it.directory } ?: continue
        val identity = inspectExisting(doc,checkpoint)
        val oldId = identity.field("gid")?.toLongOrNull()
        val oldVersion = identity.field("archiveVersion")
        if (oldId == gid && oldVersion == plan.version)
            return Placement(Destination(dir.name,doc.name),doc,dir.uri)
        if (oldId == gid && oldVersion != null) hasOtherVersion = true
        else if (dir.name.equals(primary.directory,true)) throw Halt(Problem.CONFLICT)
    }
    val chosen = profile.destination(plan,hasOtherVersion,nameOverride)
    guard(rootEntries.none { it.name.equals(chosen.directory,true) },Problem.CONFLICT)
    return Placement(chosen)
}

/** Consult the selected tree even when the app's Room history was reset or the
 * library came from another device. A name on its own never proves an edition. */
fun Library.findEdition(gid: Long, version: String, checkpoint: () -> Unit): Document? {
    for (dir in list(root)) {
        checkpoint()
        if (!dir.directory || !dir.name.startsWith("$gid-")) continue
        for (book in list(dir.uri)) {
            if (book.directory || !book.name.equals("$gid.cbz",true)) continue
            val src = inspectExisting(book,checkpoint)
            if (src.field("gid")?.toLongOrNull()==gid && src.field("archiveVersion")==version) return book
        }
    }
    return null
}

private fun Library.inspectExisting(doc: Document, checkpoint: () -> Unit): JsonObject? {
    try {
        // Only for identity checks on previously published CBZs. New inputs always
        // use a locally backed ZipFile, including STORED + data descriptor archives.
        ZipInputStream(read(doc.uri).buffered()).use { zip ->
            val skip = ByteArray(65536)
            var expanded = 0L
            repeat(MAX_COUNT) {
                checkpoint()
                val entry = zip.nextEntry ?: return null
                if (entry.name == JSON_NAME) {
                    val bytes = ByteArrayOutputStream()
                    zip.pump(bytes,MAX_METADATA,checkpoint)
                    val json = codec.parseToJsonElement(bytes.toString("UTF-8")).jsonObject
                    if (json.field("schemaVersion")=="1") return json["source"] as? JsonObject
                    return null
                }
                var len = 0L
                while (true) {
                    checkpoint()
                    val n = zip.read(skip)
                    if (n < 0) break
                    len += n
                    expanded += n
                    if (len > MAX_ENTRY || expanded > MAX_FILE) return null
                }
            }
        }
    } catch (e: CancellationException) { throw e }
    catch (_: IOException) { return null }
    catch (_: IllegalArgumentException) { return null }
    return null
}

class Publisher(private val library: Library, private val profile: ArchiveProfile) {
    suspend fun publish(
        input: File, plan: ArchivePlan, original: ArchiveArtifact, checkpoint: () -> Unit,
        save: suspend (ArchiveArtifact) -> Unit,
    ): ArchiveArtifact {
        var record = original
        val hash = checkNotNull(record.expectedHash)
        suspend fun update(value: ArchiveArtifact) { save(value); record = value }
        fun verify(uri: String) = library.read(uri).use { profile.verify(it,plan,hash,checkpoint) }
        fun matches(uri: String) = try { verify(uri); true } catch (_: IOException) { false }
        fun verifySpace() {
            library.available()?.let { guard(it>=input.length(),Problem.NO_SPACE) }
        }
        fun copy(doc: Document) {
            checkpoint()
            val result = input.inputStream().use { src ->
                library.write(doc.uri).use { dst -> src.pump(dst,input.length(),checkpoint) }
            }
            guard(result.sha==hash,Problem.VALIDATION)
            verify(doc.uri)
        }
        checkpoint()
        val folder = if (record.directoryUri != null) checkNotNull(record.directoryUri) else {
            verifySpace()
            // An interrupted folder creation may leave an empty directory, never
            // write to an unclaimed existing folder without review.
            guard(library.list(library.root).none { it.name.equals(record.directory,true) },Problem.CONFLICT)
            val made = library.create(library.root,record.directory,true)
            guard(made.directory && made.name==record.directory,Problem.CONFLICT)
            update(record.copy(directoryUri=made.uri))
            made.uri
        }
        var children = library.list(folder)
        val final = children.firstOrNull { it.name.equals(record.filename,true) }
        if (final != null) {
            if (matches(final.uri)) {
                update(record.copy(finalUri=final.uri,tempUri=null))
                return record
            }
            // The no-rename fallback journals its newly created URI before copy.
            // Remove only a strict byte prefix of our own private, verified output.
            if (record.finalUri == final.uri && record.verifiedAt == null && prefixOf(library,final,input,checkpoint)) {
                guard(library.delete(final),Problem.CONFLICT)
                update(record.copy(finalUri=null))
                children = library.list(folder)
            } else throw Halt(Problem.CONFLICT)
        }
        guard(children.none { it.name.endsWith(".cbz", true) },Problem.CONFLICT)
        guard(input.isFile && input.digest(checkpoint)==hash,Problem.VALIDATION)
        val tempName = ".ehbinder-" + record.taskId + ".part"
        val old = children.firstOrNull { it.uri==record.tempUri && it.name==tempName }
        val tmp = old ?: run {
            verifySpace()
            val made = library.create(folder,tempName,false)
            guard(made.name==tempName && !made.directory,Problem.CONFLICT)
            update(record.copy(tempUri=made.uri))
            made
        }
        var result: Document? = null
        if (tmp.rename) {
            if (old == null || !matches(tmp.uri)) copy(tmp)
            checkpoint()
            guard(library.list(folder).none { it.name.equals(record.filename,true) },Problem.CONFLICT)
            result = try { library.rename(tmp,record.filename) } catch (_: UnsupportedOperationException) { null }
            if (result == null) {
                // A provider can rename but return no URI. Do not blindly create a second file.
                result = library.list(folder).firstOrNull { it.name==record.filename }
            }
        }
        if (result == null) {
            val residue = library.list(folder).firstOrNull { it.uri==tmp.uri && it.name==tempName }
            if (residue != null) guard(library.delete(residue),Problem.STORAGE)
            update(record.copy(tempUri=null))
            verifySpace()
            checkpoint()
            guard(library.list(folder).none { it.name.equals(record.filename,true) },Problem.CONFLICT)
            result = library.create(folder,record.filename,false)
            guard(result.name==record.filename && !result.directory,Problem.CONFLICT)
            update(record.copy(finalUri=result.uri))
            copy(result)
        } else {
            guard(result.name==record.filename && !result.directory,Problem.CONFLICT)
            update(record.copy(tempUri=null,finalUri=result.uri))
            verify(result.uri)
        }
        return record
    }

    private fun prefixOf(library: Library, doc: Document, expected: File, checkpoint: () -> Unit): Boolean {
        if (!expected.isFile || doc.bytes >= expected.length()) return false
        library.read(doc.uri).buffered().use { first ->
            expected.inputStream().buffered().use { second ->
                val buffer = ByteArray(64*1024)
                val reference = ByteArray(buffer.size)
                var total = 0L
                while (true) {
                    checkpoint()
                    val n = first.read(buffer)
                    if (n < 0) return total < expected.length()
                    if (second.read(reference,0,n)!=n) return false
                    for (i in 0 until n) if (buffer[i]!=reference[i]) return false
                    total += n
                }
            }
        }
    }
}
