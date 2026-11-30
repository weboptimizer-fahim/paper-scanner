package com.paperscanner.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.paperscanner.app.data.ScanItem
import com.paperscanner.app.data.ScanRepository
import com.paperscanner.app.util.ShareHelper
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    repository: ScanRepository,
    onStartScan: () -> Unit,
    onOpenScan: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var scans by remember { mutableStateOf<List<ScanItem>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }

    // Bulk selection state
    var isSelectMode by remember { mutableStateOf(false) }
    var selectedNumbers by remember { mutableStateOf<Set<String>>(emptySet()) }

    fun refreshList() {
        scope.launch {
            scans = repository.listScans()
            selectedNumbers = selectedNumbers.intersect(scans.map { it.number }.toSet())
            if (scans.isEmpty()) isSelectMode = false
            isLoading = false
        }
    }

    fun exitSelectMode() {
        isSelectMode = false
        selectedNumbers = emptySet()
    }

    fun toggleSelection(number: String) {
        selectedNumbers = if (number in selectedNumbers) {
            selectedNumbers - number
        } else {
            selectedNumbers + number
        }
    }

    LaunchedEffect(Unit) {
        refreshList()
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.White,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                ),
                title = {
                    Text(
                        text = if (isSelectMode) "${selectedNumbers.size} selected" else "PaperScanner",
                        fontWeight = FontWeight.Bold
                    )
                },
                actions = {
                    if (isSelectMode) {
                        TextButton(onClick = { exitSelectMode() }) {
                            Text(text = "Done")
                        }
                    } else {
                        if (scans.isNotEmpty()) {
                            TextButton(onClick = {
                                isSelectMode = true
                                selectedNumbers = emptySet()
                            }) {
                                Text(text = "Select")
                            }
                        }
                        IconButton(onClick = onStartScan) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = "New Scan"
                            )
                        }
                    }
                }
            )
        },
        bottomBar = {
            if (isSelectMode) {
                Surface(
                    color = Color.White,
                    shadowElevation = 6.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = { exitSelectMode() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(text = "Cancel")
                        }
                        Button(
                            onClick = {
                                val filesToShare = scans
                                    .filter { it.number in selectedNumbers }
                                    .map { it.file }
                                ShareHelper.shareMultiple(context, filesToShare)
                            },
                            enabled = selectedNumbers.isNotEmpty(),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Share,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(text = "Share")
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        if (!isLoading && scans.isEmpty()) {
            EmptyScansView(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 32.dp),
                onScanClick = onStartScan
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentPadding = PaddingValues(vertical = 8.dp)
            ) {
                items(items = scans, key = { it.number }) { item ->
                    ScanListRow(
                        item = item,
                        isSelectMode = isSelectMode,
                        isSelected = item.number in selectedNumbers,
                        onClick = {
                            if (isSelectMode) {
                                toggleSelection(item.number)
                            } else {
                                onOpenScan(item.number)
                            }
                        },
                        onLongClick = {
                            if (!isSelectMode) {
                                isSelectMode = true
                                selectedNumbers = setOf(item.number)
                            } else {
                                toggleSelection(item.number)
                            }
                        },
                        onShare = { ShareHelper.shareSingle(context, item.file) },
                        onDelete = {
                            scope.launch {
                                repository.deleteScan(item.number)
                                refreshList()
                            }
                        }
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
}

@Composable
private fun EmptyScansView(
    modifier: Modifier = Modifier,
    onScanClick: () -> Unit
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = Icons.Outlined.Description,
            contentDescription = null,
            modifier = Modifier.size(64.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "No scans yet",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Scan a paper with a number in the top-right corner",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(24.dp))
        Button(onClick = onScanClick) {
            Text(text = "Scan Paper")
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ScanListRow(
    item: ScanItem,
    isSelectMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    val formattedDate = remember(item.savedAtMillis) {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            .format(Date(item.savedAtMillis))
    }
    val sizeKb = remember(item.sizeBytes) {
        val kb = item.sizeBytes / 1024.0
        if (kb < 1024.0) String.format("%.1f KB", kb) else String.format("%.2f MB", kb / 1024.0)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        if (isSelectMode) {
            Checkbox(
                checked = isSelected,
                onCheckedChange = { onClick() }
            )
            Spacer(modifier = Modifier.width(8.dp))
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.number,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "$formattedDate · ${item.file.name} · $sizeKb",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (!isSelectMode) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onShare) {
                    Icon(
                        imageVector = Icons.Default.Share,
                        contentDescription = "Share scan ${item.number}",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription = "Delete scan ${item.number}",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}
