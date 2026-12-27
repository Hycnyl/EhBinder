// SPDX-License-Identifier: GPL-3.0-or-later
package com.hycnyl.ehbinder.data

import androidx.room.*
import com.hycnyl.ehbinder.site.*
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject

enum class Order { NONE, CONFIRMED, SUBMITTING, PREPARING, VERIFY, UNKNOWN, REVIEW, GRANTED, DISPATCHED }
enum class Transfer { NONE, QUEUED, RUNNING, COMPLETE, FAILED, REMOVED }
enum class Metadata { MISSING, FETCH, READY, FAILED, LOCAL }
enum class Work { NONE, QUEUED, SCANNING, REVIEW, WRITING, FAILED, DONE, CLEANUP, CLEANING }
enum class Lane { IDLE, DOWNLOAD, PROCESS }
enum class Problem {
    NONE, NETWORK, AUTH, PRICE, VERIFY, EXPIRED, FUNDS, HATH, METERED, INVALID_ZIP, STORAGE, SOURCE,
    METADATA, PERMISSION, NO_SPACE, CONFLICT, ALREADY, VALIDATION, DAMAGED_IMAGE, ATTACHMENTS,
    EMPTY, LIMIT, ENCRYPTED, DUPLICATE, CHANGED, CLEANUP, INTERRUPTED, UNSUPPORTED, REJECTED,
    RECONNECTING, CHECKING, RANGE, COOLDOWN,
}

@Entity(tableName = "tasks", indices = [Index(value = ["key"], unique = true)])
data class ArchiveTask(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val key: String,
    val created: Long = System.currentTimeMillis(),
    val priority: Long = 0,
    val externalUri: String? = null,
    val originalName: String = "",
    val title: String = "",
    val cover: String? = null,
    val site: String? = null, val gid: Long? = null, val token: String? = null,
    val account: String? = null, val version: String = "local", val remote: Boolean = false,
    val quote: String? = null, val confirmedAt: Long = 0, val submittedAt: Long? = null,
    val auto: Boolean = true,
    val order: Order = Order.NONE, val transfer: Transfer = Transfer.NONE,
    val metadata: Metadata = Metadata.MISSING, val work: Work = Work.NONE,
    val lane: Lane = Lane.IDLE, val paused: Boolean = false, val cancelled: Boolean = false,
    val problem: Problem = Problem.NONE,
    val bytes: Long = 0, val total: Long = -1, val speed: Long = 0,
    val etag: String? = null, val encryptedLink: String? = null, val sourceHash: String? = null,
    val target: String = "", val profile: String = "mihon-cbz-v1", val nameOverride: String = "",
    val allowPartial: Boolean = false, val keepSource: Boolean = false,
    val page: Int = 0, val pages: Int = 0, val output: String? = null,
    val hidden: Boolean = false,
) {
    val ref get() = if (site == null || gid == null || token == null) null else GalleryRef(Site.valueOf(site), gid, token)
    val imported get() = externalUri != null
    val ready get() = transfer == Transfer.COMPLETE
    val finished get() = work in setOf(Work.DONE, Work.CLEANUP, Work.CLEANING) || order == Order.DISPATCHED
    val needsAttention get() = order in setOf(Order.UNKNOWN, Order.REVIEW) ||
        work in setOf(Work.REVIEW,Work.FAILED,Work.CLEANUP) || transfer == Transfer.FAILED ||
        (metadata == Metadata.FAILED && !allowPartial && !finished)
    val canRestartDownload get() = lane == Lane.IDLE && order == Order.GRANTED && transfer == Transfer.FAILED &&
        encryptedLink != null && bytes > 0 && !imported && !remote && problem in setOf(Problem.RANGE, Problem.INVALID_ZIP)
    val safeToRemove get() = lane == Lane.IDLE && order !in setOf(Order.SUBMITTING,Order.UNKNOWN,Order.PREPARING, Order.VERIFY)
    val active get() = lane != Lane.IDLE || (!paused && !cancelled && (transfer == Transfer.QUEUED ||
        order in setOf(Order.CONFIRMED,Order.VERIFY,Order.PREPARING) || work in setOf(Work.QUEUED,Work.CLEANING) || metadata == Metadata.FETCH))
}

@Entity(tableName = "snapshots")
data class GallerySnapshot(@PrimaryKey val taskId: String, val raw: String,
    val fetched: Long, val source: String, val complete: Boolean) {
    fun data() = codec.parseToJsonElement(raw) as JsonObject
}

@Entity(tableName = "artifacts", indices = [Index(value = ["tree", "gid", "version"])])
data class ArchiveArtifact(
    @PrimaryKey val taskId: String, val tree: String, val gid: Long?, val version: String,
    val profile: String, val directory: String, val filename: String,
    val planFile: String, val planHash: String,
    val sourceHash: String, val expectedHash: String? = null, val directoryUri: String? = null,
    val tempUri: String? = null, val finalUri: String? = null,
    val verifiedAt: Long? = null, val cleaned: Boolean = false,
)

@Dao
interface TaskDao {
    @Query("SELECT * FROM tasks WHERE hidden=0 ORDER BY priority DESC, created DESC") fun observe(): Flow<List<ArchiveTask>>
    @Query("SELECT * FROM tasks ORDER BY created DESC") fun observeAll(): Flow<List<ArchiveTask>>
    @Query("SELECT * FROM tasks WHERE id=:id") suspend fun find(id: String): ArchiveTask?
    @Query("SELECT * FROM tasks WHERE `key`=:value") suspend fun byKey(value: String): ArchiveTask?
    @Query("SELECT * FROM tasks") suspend fun all(): List<ArchiveTask>
    @Upsert suspend fun save(item: ArchiveTask)
    @Upsert suspend fun save(item: GallerySnapshot)
    @Upsert suspend fun save(item: ArchiveArtifact)
    @Query("SELECT * FROM snapshots WHERE taskId=:id") suspend fun snapshot(id: String): GallerySnapshot?
    @Query("DELETE FROM artifacts WHERE taskId=:id AND verifiedAt IS NULL") suspend fun forgetPlan(id: String)
    @Query("SELECT * FROM artifacts WHERE taskId=:id") suspend fun artifact(id: String): ArchiveArtifact?
    @Query("SELECT * FROM artifacts WHERE tree=:tree AND gid=:gid AND verifiedAt IS NOT NULL")
    suspend fun books(tree: String, gid: Long): List<ArchiveArtifact>
    @Query("""SELECT * FROM artifacts WHERE tree=:tree AND sourceHash=:hash
        AND gid IS :gid AND version=:version AND verifiedAt IS NOT NULL
        ORDER BY verifiedAt DESC LIMIT 1""")
    suspend fun byHash(tree: String, hash: String, gid: Long?, version: String): ArchiveArtifact?
    @Query("""SELECT * FROM tasks WHERE hidden=0 AND lane='IDLE' AND paused=0 AND cancelled=0 AND
        (metadata='FETCH' OR `order` IN ('CONFIRMED','VERIFY','PREPARING') OR transfer='QUEUED')
        ORDER BY priority DESC, created LIMIT 1""")
    suspend fun nextDownload(): ArchiveTask?
    @Query("""SELECT * FROM tasks WHERE hidden=0 AND lane='IDLE' AND paused=0 AND cancelled=0 AND
        work IN ('QUEUED','CLEANING') AND (transfer='COMPLETE' OR externalUri IS NOT NULL OR work='CLEANING')
        ORDER BY priority DESC, created LIMIT 1""")
    suspend fun nextProcess(): ArchiveTask?
    @Query("SELECT COUNT(*) FROM tasks WHERE lane=:lane") suspend fun active(lane: Lane): Int
}

@Database(entities = [ArchiveTask::class, GallerySnapshot::class, ArchiveArtifact::class],version = 1, exportSchema = true)
abstract class BinderDatabase : RoomDatabase() { abstract fun tasks(): TaskDao }

class TaskStore(val db: BinderDatabase) {
    val dao = db.tasks()
    suspend fun edit(id: String, change: (ArchiveTask) -> ArchiveTask): ArchiveTask = db.withTransaction {
        val task = change(checkNotNull(dao.find(id)))
        dao.save(task)
        task
    }
    suspend fun claim(lane: Lane): ArchiveTask? = db.withTransaction {
        if (dao.active(lane) != 0) return@withTransaction null
        val next = if (lane == Lane.DOWNLOAD) dao.nextDownload() else dao.nextProcess()
        next?.copy(lane = lane)?.also { dao.save(it) }
    }
    suspend fun release(id: String) = edit(id) { it.copy(lane = Lane.IDLE, speed = 0) }
    suspend fun record(id: String, ref: GalleryRef, raw: JsonObject, source: String, japanese: Boolean): ArchiveTask =
        db.withTransaction {
            val complete = raw.field("filecount")?.toIntOrNull()?.let { it > 0 } == true && raw.title(false) != null
            dao.save(GallerySnapshot(id, raw.toString(), System.currentTimeMillis(), source, complete))
            edit(id) { it.copy(site = ref.site.name, gid = ref.gid, token = ref.token,
                metadata = if (complete) Metadata.READY else Metadata.FAILED,
                title = raw.title(japanese) ?: it.title, cover = raw.field("thumb")?.takeIf { link -> link.startsWith("https://") }) }
        }
}
