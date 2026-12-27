package com.hycnyl.ehbinder.engine

import com.hycnyl.ehbinder.data.*
import com.hycnyl.ehbinder.site.*
import kotlinx.coroutines.delay

interface LinkVault {
    fun seal(id: String, clear: String): String
    fun open(id: String, sealed: String): String
}

fun ArchiveTask.afterInterruption(): ArchiveTask {
    val next = copy(lane = Lane.IDLE, speed = 0,
        order = if (order == Order.SUBMITTING) Order.UNKNOWN else order,
        transfer = if (transfer == Transfer.RUNNING) Transfer.QUEUED else transfer,
        work = when (work) {
            Work.SCANNING, Work.WRITING -> Work.QUEUED
            Work.CLEANING -> Work.CLEANUP
            else -> work
        })
    return when {
        order == Order.SUBMITTING -> next.copy(problem = Problem.VERIFY)
        problem == Problem.RECONNECTING || problem == Problem.CHECKING -> next.copy(problem = Problem.NONE)
        else -> next
    }
}

fun ArchiveTask.withSource(size: Long, digest: String): ArchiveTask = copy(
    order = if (imported) Order.NONE else Order.GRANTED,
    transfer = Transfer.COMPLETE, bytes = size, total = size, sourceHash = digest, speed = 0,
    encryptedLink = null, etag = null, problem = Problem.NONE,
    work = if (auto && (metadata == Metadata.READY || allowPartial || imported)) Work.QUEUED else Work.NONE,
)

fun ArchiveTask.canReuseQuote(now: ArchiveOption, accountId: String?): Boolean {
    val agreed = quote?.let { codec.decodeFromString<ArchiveOption>(it) } ?: return false
    return accountId != null && accountId == account && now.id == agreed.id &&
        now.price != null && now.price == agreed.price && now.size.trim() == agreed.size.trim()
}

class Orders(
    private val site: ArchiveSite,
    private val vault: LinkVault,
    private val write: suspend (String, (ArchiveTask) -> ArchiveTask) -> ArchiveTask,
    private val pollDelay: Long = 1500L,
) {
    suspend fun step(task: ArchiveTask) {
        val ref = checkNotNull(task.ref)
        val id = task.id
        val checkOnly = task.order in setOf(Order.VERIFY,Order.PREPARING)
        if (site.account() == null || site.account() != task.account) {
            write(id) { it.copy(order = if (checkOnly) Order.UNKNOWN else Order.REVIEW, problem = Problem.AUTH) }
            return
        }
        val reply = if (checkOnly) {
            attempt { site.check(ref) }.getOrDefault(Reply("UNKNOWN"))
        } else {
            check(task.order == Order.CONFIRMED)
            val choices = attempt { site.quotes(ref).first }
            if (choices.isFailure) {
                write(id) { it.copy(paused = true,problem = Problem.NETWORK) }
                return
            }
            val choice = choices.getOrThrow().singleOrNull { it.res == task.version && it.isHath == task.remote }
            if (choice == null || !task.canReuseQuote(choice,site.account())) {
                write(id) { it.copy(order = Order.REVIEW, problem = Problem.PRICE) }
                return
            }
            // A committed fence before the one permitted POST. Pausing, crashes or
            // cancellation after this point can only trigger a read-only check.
            val submitted = write(id) {
                check(it.order == Order.CONFIRMED && it.lane == Lane.DOWNLOAD && !it.paused && !it.cancelled)
                it.copy(order = Order.SUBMITTING, submittedAt = System.currentTimeMillis())
            }
            attempt { site.submit(ref,choice,checkNotNull(submitted.account)) }.getOrDefault(Reply("UNKNOWN"))
        }
        var status = reply
        if (!task.remote && status.state == "PREPARING") {
            write(id) { it.copy(order = Order.PREPARING) }
            for (i in 1..3) {
                delay(pollDelay * i)
                if (site.account() != task.account) break
                status = attempt { site.check(ref) }.getOrDefault(Reply("UNKNOWN"))
                if (status.state != "PREPARING") break
            }
        }
        val link = status.href?.takeIf { status.state == "READY" && !task.remote }
        val encrypted = link?.let { vault.seal(id,it) }
        write(id) {
            when {
                encrypted != null -> it.copy(order = Order.GRANTED, encryptedLink = encrypted,
                    transfer = Transfer.QUEUED, problem = Problem.NONE,
                    // A renewed URL can represent another resource. Check its bytes.
                    etag = if (checkOnly) null else it.etag)
                status.state == "DISPATCHED" && task.remote -> it.copy(order = Order.DISPATCHED,problem = Problem.NONE)
                status.state == "FUNDS" -> it.copy(order = Order.REVIEW, problem = Problem.FUNDS)
                status.state == "NO_CLIENT" -> it.copy(order = Order.REVIEW, problem = Problem.HATH)
                else -> it.copy(order = Order.UNKNOWN, problem = Problem.VERIFY)
            }
        }
    }
}
