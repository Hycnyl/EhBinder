package com.hycnyl.ehbinder.engine

import com.hycnyl.ehbinder.site.*
import com.hycnyl.ehbinder.data.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.*

class OrdersTest {
    private val initial = ArchiveOption("org","","1 MB","1,300 GP",false)
    private var offer = initial
    private var activeId = "first"
    private var count = 0
    private var checks = 0
    private var reply = Reply("UNKNOWN")
    private var response = Reply("UNKNOWN")
    private var record = ArchiveTask(key = "test", site = "E", gid = 123, token = "012345abcd", version = "org",
        account = "first",quote = codec.encodeToString(initial), order = Order.CONFIRMED,lane = Lane.DOWNLOAD)
    private val api = object : ArchiveSite {
        override fun account() = activeId
        override suspend fun quotes(ref: GalleryRef) = listOf(offer) to null
        override suspend fun metadata(refs: List<GalleryRef>) = emptyMap<GalleryRef,JsonObject>()
        override suspend fun submit(ref: GalleryRef, option: ArchiveOption, account: String): Reply {
            check(record.order == Order.SUBMITTING && record.submittedAt != null)
            count++
            return reply
        }
        override suspend fun check(ref: GalleryRef): Reply { checks++; return response }
    }
    private val vault = object : LinkVault {
        override fun seal(id: String, clear: String) = "sealed"
        override fun open(id: String, sealed: String) = error("not used")
    }
    private val orders = Orders(api,vault,{ _, change -> record = change(record); record },0)

    @Test fun crashFenceAndLostResponseNeverResubmit() = runBlocking {
        Assert.assertEquals(Order.UNKNOWN,record.copy(order = Order.SUBMITTING).afterInterruption().order)
        orders.step(record)
        Assert.assertEquals(Order.UNKNOWN,record.order)
        record=record.copy(order=Order.VERIFY)
        orders.step(record)
        Assert.assertEquals(Order.UNKNOWN,record.order)
        Assert.assertEquals(1,count)
        Assert.assertEquals(1,checks)
    }
    @Test fun changedAccountPriceCurrencyAndSizeStopSubmission() = runBlocking {
        val saved=record
        for (change in listOf(initial.copy(cost="1,300 Credits"), initial.copy(cost="unknown"),
            initial.copy(cost="1301 GP"),initial.copy(res="res"),initial.copy(size="3 GB"))) {
            record=saved
            offer=change
            orders.step(record)
            Assert.assertEquals(Order.REVIEW,record.order)
        }
        record=saved
        activeId="new"
        orders.step(record)
        Assert.assertEquals(Order.REVIEW,record.order)
        Assert.assertEquals(0,count)
    }
    @Test fun waitsWithGetOnlyThenProtectsLink() = runBlocking {
        reply=Reply("PREPARING")
        response=Reply("READY","https://example.org/pkg")
        orders.step(record)
        Assert.assertEquals(Order.GRANTED,record.order)
        Assert.assertEquals("sealed",record.encryptedLink)
        Assert.assertEquals(1,count)
        Assert.assertEquals(1,checks)
        val complete = record.withSource(100,"digest")
        Assert.assertEquals(Work.NONE,complete.work)
        Assert.assertNull(complete.encryptedLink)
        Assert.assertEquals(Work.QUEUED,record.copy(metadata=Metadata.READY).withSource(100,"digest").work)
        Assert.assertEquals(Work.NONE,record.copy(auto=false,metadata=Metadata.READY).withSource(100,"digest").work)
    }
    @Test fun remoteDispatchNeverDownloads() = runBlocking {
        offer = initial.copy(isHath = true)
        record = record.copy(quote=codec.encodeToString(offer), remote=true)
        reply=Reply("DISPATCHED")
        orders.step(record)
        Assert.assertEquals(Order.DISPATCHED,record.order)
        Assert.assertEquals(Transfer.NONE,record.transfer)
        Assert.assertEquals(Work.NONE,record.work)
    }

    @Test fun cleanupRetryWakesProcessingOnlyAndCannotRepeatAnOrder() {
        val retry = record.copy(order=Order.GRANTED,transfer=Transfer.COMPLETE,
            lane=Lane.IDLE,work=Work.CLEANING)
        Assert.assertTrue(retry.active)
        val interrupted = retry.afterInterruption()
        Assert.assertFalse(interrupted.active)
        Assert.assertEquals(Work.CLEANUP,interrupted.work)
        Assert.assertEquals(Order.GRANTED,interrupted.order)
        Assert.assertTrue(interrupted.ready)
    }
}
