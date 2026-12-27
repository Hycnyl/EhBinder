package com.hycnyl.ehbinder.ui

import androidx.compose.runtime.Composable
import com.hycnyl.ehbinder.Action
import com.hycnyl.ehbinder.data.*

@Composable
fun stateLabel(item: ArchiveTask) = with(item) {
    when {
        order == Order.UNKNOWN -> t("待核实","Check order")
        order == Order.REVIEW -> t("需要重新确认","Review price")
        work == Work.CLEANUP -> t("已归档，待清理","Archived · cleanup pending")
        work == Work.CLEANING -> t("清理暂存","Cleaning up")
        work == Work.DONE -> if (problem == Problem.ALREADY) t("已有成品","Already archived") else t("已归档","Archived")
        order == Order.DISPATCHED -> t("已派单至 H@H","Sent to H@H")
        cancelled -> t("已取消","Cancelled")
        paused -> t("已暂停","Paused")
        metadata == Metadata.FETCH -> t("获取资料","Fetching metadata")
        work == Work.REVIEW -> t("需要确认","Review needed")
        work == Work.FAILED -> t("处理失败","Processing failed")
        work == Work.WRITING -> t("正在归档","Writing CBZ")
        work == Work.SCANNING -> t("正在分析","Scanning")
        work == Work.QUEUED -> t("等待处理","Waiting to process")
        order == Order.SUBMITTING -> t("正在申请","Submitting")
        order == Order.PREPARING || order == Order.VERIFY -> t("正在核实","Checking order")
        transfer == Transfer.RUNNING && problem == Problem.RECONNECTING -> t("断线，自动重连中","Reconnecting")
        transfer == Transfer.RUNNING && problem == Problem.CHECKING -> t("校验 ZIP 中","Verifying ZIP")
        transfer == Transfer.RUNNING -> t("下载中","Downloading")
        transfer == Transfer.FAILED -> t("下载失败","Download failed")
        transfer == Transfer.REMOVED -> t("原包已删除","Source removed")
        ready && metadata == Metadata.FAILED && !allowPartial -> t("待补全资料","Metadata missing")
        ready -> t("已下载","Downloaded")
        imported -> t("待处理","Ready to process")
        else -> t("排队中","Queued")
    }
}

@Composable
fun problemLabel(p: Problem): String = when (p) {
    Problem.NONE -> ""
    Problem.RECONNECTING -> t("连接中断，正在自动重试…","Connection lost. Retrying automatically…")
    Problem.CHECKING -> t("正在校验 ZIP…","Verifying ZIP…")
    Problem.RANGE -> t("服务器未提供匹配的续传内容，已保留进度。可换回原网络重试，或确认从头下载。","No matching range from the server. Progress saved. Retry on the previous network or start over.")
    Problem.COOLDOWN -> t("站点繁忙或已限流，自动重连已停止。请稍后重试。","Server busy or rate limited. Automatic retries stopped. Try again later.")
    Problem.AUTH -> t("请登录原账户，或重新核对申请账户。","Sign in to the original account or review the order.")
    Problem.FUNDS -> t("站点提示余额不足。","The site reported insufficient funds.")
    Problem.PRICE -> t("版本、费用或账户有变化，请重新查价确认。","Version, cost or account changed. Review the new price.")
    Problem.VERIFY -> t("站点未明确回复。先核实原申请，重新申请可能再次扣费。","No clear response. Check the order first. A new order may charge again.")
    Problem.EXPIRED -> t("链接可能过期或受 IP 限制。可切回原网络重试，或核实原申请。每条链接最多允许两个 /24 网段。","Link expired or IP restricted. Retry on the previous network or check the order. Each link allows up to two /24 networks.")
    Problem.HATH -> t("此账户尚未绑定 H@H 客户端。","No H@H client is linked to this account.")
    Problem.METERED -> t("等待非计费网络，可在连上后继续。","Resume on an unmetered connection.")
    Problem.METADATA -> t("资料不完整。可单独补全或按现有资料处理。","Retry metadata or process with the available details.")
    Problem.NETWORK -> t("传输中断，请检查网络后继续。","Connection interrupted. Check the network and resume.")
    Problem.INVALID_ZIP -> t("文件不完整或 ZIP 损坏。请检查原包。","Invalid or incomplete ZIP. Check the source.")
    Problem.NO_SPACE -> t("空间不足。释放暂存或书库空间后重试。","Free space in staging or the library, then retry.")
    Problem.STORAGE -> t("无法完成读写。检查存储空间和目录权限。","Storage error. Check space and folder access.")
    Problem.SOURCE -> t("原包不可读，请检查文件并重新授权。","Cannot read the source. Check the file and grant access.")
    Problem.PERMISSION -> t("请重新选择 Mihon 的 local 目录并授予读写权限。","Reselect Mihon's local folder and allow read/write access.")
    Problem.CONFLICT -> t("目标名称已占用，未覆盖文件。请核实已有文件或更名。","Name in use. Nothing was overwritten. Check the target or rename.")
    Problem.ALREADY -> t("同版本成品已存在，已跳过。","This edition already exists. Skipped.")
    Problem.VALIDATION -> t("回读校验失败。已保留原包，请检查目标文件。","Read-back verification failed. Check the destination. Source retained.")
    Problem.DAMAGED_IMAGE -> t("发现损坏或不支持的图片。修复原包后请重新导入。","Damaged or unsupported image. Repair the source and import it again.")
    Problem.ATTACHMENTS -> t("附件、资料或页数仍需核对，已保留暂存原包。","Check attachments, metadata or page count. Staged source retained.")
    Problem.EMPTY -> t("没有可归档的图片。","No supported images found.")
    Problem.LIMIT -> t("条目数量或大小异常，请检查压缩包。","Unusual entry size or count. Check the archive.")
    Problem.ENCRYPTED -> t("请先在本机解密压缩包。","Decrypt the archive before importing.")
    Problem.DUPLICATE -> t("原包有重名条目，请更名后再处理。","Duplicate entries. Rename them in the source.")
    Problem.CHANGED -> t("原包自分析后已改变，未删除文件。请重新分析。","Source changed after scanning. Nothing was deleted. Rescan it.")
    Problem.CLEANUP -> t("成品已校验。可单独重试清理。","Output verified. Retry cleanup separately.")
    Problem.INTERRUPTED -> t("任务中断，可从检查点继续。","Interrupted. Resume from the checkpoint.")
    Problem.UNSUPPORTED -> t("格式不受支持。请使用普通 ZIP 或 CBZ。","Unsupported format. Use a standard ZIP or CBZ.")
    Problem.REJECTED -> t("站点拒绝了申请，请核对账户。","The site refused the order. Check the account.")
}

@Composable
fun label(op: Action, task: ArchiveTask) = when (op) {
    Action.PAUSE -> t("暂停","Pause")
    Action.CANCEL -> t("取消任务","Cancel task")
    Action.RESUME -> t("继续","Resume")
    Action.RETRY_LINK -> t("重试原链接","Retry link")
    Action.RESTART -> t("从头下载","Start over")
    Action.FIRST -> t("移到队首","Move to front")
    Action.RETRY -> when {
        task.order == Order.UNKNOWN -> t("核实原申请","Check order")
        task.work == Work.CLEANUP -> t("重试清理","Retry cleanup")
        task.work == Work.FAILED -> t("重试处理","Retry processing")
        task.bytes > 0 -> t("继续下载","Resume download")
        else -> t("重试下载","Retry download")
    }
    Action.REPRICE -> t("重新查价","Review price")
    Action.META -> t("补全资料","Retry metadata")
    Action.PROCESS -> t("批量处理","Process")
    Action.PARTIAL -> t("按当前资料处理","Use current details")
    Action.HIDE -> t("移除记录","Remove from list")
    Action.DELETE -> t("删除原包","Delete source")
}
