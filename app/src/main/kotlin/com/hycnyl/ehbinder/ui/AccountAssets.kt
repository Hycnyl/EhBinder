// SPDX-License-Identifier: GPL-3.0-or-later
// Quota and balance presentation adapted from Revived's AvatarIcon, FundsItem
// and ArchiveList (d47ea5ba). Amounts stay in the site's exact GP and C units.
package com.hycnyl.ehbinder.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.hycnyl.ehbinder.site.Account
import com.hycnyl.ehbinder.site.Funds
import java.text.NumberFormat
import java.util.Locale

private fun Number.grouped(): String = NumberFormat.getIntegerInstance(Locale.US).format(this)

@Composable
fun Balance(account: Account) {
    val limits = account.limits
    val c = MaterialTheme.colorScheme
    val ratio = limits?.takeIf { it.maximum > 0 && it.current >= 0 }?.let {
        (it.current.toDouble() / it.maximum).coerceIn(0.0, 1.0).toFloat()
    }
    val color = when {
        ratio == 1f -> c.error
        ratio != null && ratio >= .8f -> c.tertiary
        else -> c.primary
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(t("图片配额","Image quota"), Modifier.padding(end = 8.dp),
                style = MaterialTheme.typography.labelLarge, color = c.onSurfaceVariant)
            if (ratio != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(limits.current.grouped(), style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold, color = color)
                    Text(" / " + limits.maximum.grouped(), style = MaterialTheme.typography.labelLarge,
                        color = c.onSurfaceVariant)
                }
            } else {
                Text(when {
                    limits == null -> "—"
                    limits.maximum == 0 -> t("无限制","Unlimited")
                    limits.maximum < 0 -> t("受限","Restricted")
                    else -> "—"
                }, color = if (limits != null && limits.maximum < 0) c.error else c.onSurfaceVariant,
                    style = MaterialTheme.typography.labelLarge)
            }
        }
        if (ratio != null) {
            val progress by animateFloatAsState(ratio, label = "quota")
            LinearWavyProgressIndicator(
                progress = { progress.coerceIn(0f,1f) }, color = color,
                trackColor = c.surfaceContainerHighest,
                modifier = Modifier.fillMaxWidth().height(12.dp),
            )
        }
        FundsStrip(account.funds)
    }
}

@Composable
fun FundsStrip(funds: Funds?) {
    val gp = funds?.gp?.grouped() ?: "—"
    val credit = funds?.credit?.grouped() ?: "—"
    val style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum")
    val measure = rememberTextMeasurer()
    val widest = maxOf(measure.measure(gp,style).size.width, measure.measure(credit,style).size.width)
    val minimum = with(LocalDensity.current) { widest.toDp() + 44.dp + 24.dp * fontScale }
    val c = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = if (maxWidth >= minimum * 2 + 8.dp) (maxWidth - 8.dp) / 2 else maxWidth
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = 2) {
            for ((unit,amount) in listOf("GP" to gp, "C" to credit)) {
                Surface(
                    modifier = Modifier.width(width).semantics(mergeDescendants = true) {},
                    shape = MaterialTheme.shapes.medium, color = c.surfaceContainerLow,
                    border = BorderStroke(1.dp,c.outlineVariant),
                ) {
                    Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = if (unit == "GP") c.primaryContainer else c.tertiaryContainer,
                        ) {
                            Box(Modifier.widthIn(min = 32.dp).padding(horizontal = 6.dp, vertical = 4.dp),
                                contentAlignment = Alignment.Center) {
                                Text(unit, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            }
                        }
                        Text(amount, style = style, color = c.onSurface)
                    }
                }
            }
        }
    }
}
