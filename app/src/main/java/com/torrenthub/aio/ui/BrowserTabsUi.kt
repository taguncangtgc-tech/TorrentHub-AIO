package com.torrenthub.aio.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.torrenthub.aio.R

@Composable
private fun tabLabel(tab: BrowserTab): String =
    tab.title.ifBlank { tab.url }.ifBlank { stringResource(R.string.browser_tab_untitled) }

/** Kotak berisi jumlah tab; membuka daftar tab. */
@Composable
fun BrowserTabCountButton(count: Int, onClick: () -> Unit) {
    val p = AppTheme.palette
    val description = stringResource(R.string.browser_tabs_open_cd, count)
    IconButton(onClick = onClick, modifier = Modifier.size(34.dp).semantics { contentDescription = description }) {
        Box(
            modifier = Modifier.size(20.dp).border(1.5.dp, p.textPrimary, RoundedCornerShape(5.dp)),
            contentAlignment = Alignment.Center
        ) {
            Text(count.toString(), fontSize = 10.sp, lineHeight = 11.sp, fontWeight = FontWeight.Bold, color = p.textPrimary)
        }
    }
}

/** Deretan tab ringkas untuk layar lebar. */
@Composable
fun BrowserTabStrip(browser: BrowserTabsState) {
    val p = AppTheme.palette
    val listState = rememberLazyListState()
    val activeIndex = browser.tabs.indexOfFirst { it.id == browser.activeId }
    LaunchedEffect(browser.activeId, browser.tabs.size) {
        if (activeIndex >= 0 && listState.layoutInfo.visibleItemsInfo.none { it.index == activeIndex }) {
            listState.animateScrollToItem(activeIndex)
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 4.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        LazyRow(
            state = listState,
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            items(browser.tabs, key = { it.id }) { tab ->
                val selected = tab.id == browser.activeId
                Surface(
                    color = if (selected) p.chipBg else p.subCardSurface,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, if (selected) p.accentBlue else p.borderColor),
                    modifier = Modifier.width(170.dp).clickable { browser.select(tab.id) }
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            tabLabel(tab),
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            color = p.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).padding(start = 8.dp)
                        )
                        IconButton(onClick = { browser.close(tab.id) }, modifier = Modifier.size(28.dp)) {
                            Icon(
                                Icons.Default.Close, contentDescription = stringResource(R.string.browser_tab_close_cd),
                                tint = p.textMuted, modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }
        }
        IconButton(onClick = { browser.newTab() }, modifier = Modifier.size(32.dp)) {
            Icon(Icons.Default.Add, contentDescription = stringResource(R.string.browser_tab_new_cd), tint = p.textPrimary)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserTabsSheet(browser: BrowserTabsState, onDismiss: () -> Unit) {
    val p = AppTheme.palette
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = p.barSurface) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                stringResource(R.string.browser_tabs_title, browser.tabs.size),
                fontSize = 15.sp, fontWeight = FontWeight.Bold, color = p.textPrimary
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        browser.newTab()
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(stringResource(R.string.browser_tab_new), fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = {
                        browser.closeAll()
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(stringResource(R.string.browser_tabs_close_all), fontSize = 12.sp, color = p.accentRed)
                }
            }
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(browser.tabs, key = { it.id }) { tab ->
                    val selected = tab.id == browser.activeId
                    Surface(
                        color = p.cardSurface,
                        shape = RoundedCornerShape(10.dp),
                        border = if (selected) BorderStroke(1.5.dp, p.accentBlue) else p.cardBorder,
                        modifier = Modifier.fillMaxWidth().clickable {
                            browser.select(tab.id)
                            onDismiss()
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    tabLabel(tab), fontSize = 13.sp, fontWeight = FontWeight.Bold,
                                    color = p.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                                Text(tab.url, fontSize = 11.sp, color = p.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (tab.isLoading) CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                            IconButton(onClick = { browser.close(tab.id) }) {
                                Icon(
                                    Icons.Default.Close, contentDescription = stringResource(R.string.browser_tab_close_cd),
                                    tint = p.textMuted, modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Menu tekan-lama pada tautan. */
@Composable
fun BrowserLinkDialog(link: String, onOpenInNewTab: () -> Unit, onCopy: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.browser_link_title), fontWeight = FontWeight.Bold) },
        text = { Text(link, fontSize = 12.sp, maxLines = 4, overflow = TextOverflow.Ellipsis) },
        confirmButton = {
            Button(onClick = onOpenInNewTab) {
                Text(stringResource(R.string.browser_link_open_new_tab), fontSize = 12.sp)
            }
        },
        dismissButton = {
            TextButton(onClick = onCopy) {
                Text(stringResource(R.string.browser_link_copy), fontSize = 12.sp)
            }
        }
    )
}
