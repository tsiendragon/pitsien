package com.sam.pidash.ui.live

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.sam.pidash.domain.model.LiveGroup
import com.sam.pidash.ui.theme.PiType
import com.sam.pidash.ui.theme.Radii
import com.sam.pidash.ui.theme.Spacing
import kotlinx.coroutines.launch

/** Blank and unchanged names are rejected; only the trimmed new name is submitted. */
internal fun canRenameGroup(draft: String, currentName: String, busy: Boolean): Boolean =
    !busy && draft.isNotBlank() && draft.trim() != currentName

/** Shared machine groups: creation, one-at-a-time inline renaming and confirmed deletion. */
@Composable
internal fun LiveGroupsDialog(
    groups: List<LiveGroup>,
    groupName: String,
    busy: Boolean,
    error: String?,
    onGroupNameChange: (String) -> Unit,
    onBusyChange: (Boolean) -> Unit,
    onErrorChange: (String?) -> Unit,
    onCreate: () -> Unit,
    onRename: suspend (String, String) -> Result<Unit>,
    onDelete: suspend (String) -> Result<Unit>,
    onDismiss: () -> Unit,
) {
    fun dismiss() {
        if (!busy) {
            onErrorChange(null)
            onDismiss()
        }
    }

    AlertDialog(
        shape = Radii.sheet,
        onDismissRequest = ::dismiss,
        title = { Text("本机分组", style = PiType.pageTitle) },
        text = {
            LiveGroupsContent(
                groups = groups,
                groupName = groupName,
                busy = busy,
                error = error,
                onGroupNameChange = onGroupNameChange,
                onBusyChange = onBusyChange,
                onErrorChange = onErrorChange,
                onCreate = onCreate,
                onRename = onRename,
                onDelete = onDelete,
            )
        },
        confirmButton = {
            TextButton(enabled = !busy && groupName.isNotBlank(), onClick = onCreate) {
                Text(if (busy) "提交中…" else "新建分组")
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = ::dismiss) { Text("关闭") }
        },
    )
}

/** Dialog body, kept independent of Popup so its real controls can be tested on the JVM. */
@Composable
internal fun LiveGroupsContent(
    groups: List<LiveGroup>,
    groupName: String,
    busy: Boolean,
    error: String?,
    onGroupNameChange: (String) -> Unit,
    onBusyChange: (Boolean) -> Unit,
    onErrorChange: (String?) -> Unit,
    onCreate: () -> Unit,
    onRename: suspend (String, String) -> Result<Unit>,
    onDelete: suspend (String) -> Result<Unit>,
) {
    val scope = rememberCoroutineScope()
    var renamingId by remember { mutableStateOf<String?>(null) }
    var renameDraft by remember { mutableStateOf("") }
    // Deleting is irreversible, so the first tap only arms the row (same as the web list).
    var armedDeleteId by remember { mutableStateOf<String?>(null) }
    var deletingId by remember { mutableStateOf<String?>(null) }

    Column(
        Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        groups.forEach { group ->
            if (renamingId == group.id) {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    OutlinedTextField(
                        value = renameDraft,
                        onValueChange = { renameDraft = it },
                        label = { Text("分组名") },
                        enabled = !busy,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(
                            enabled = !busy,
                            onClick = {
                                renamingId = null
                                renameDraft = ""
                                armedDeleteId = null
                                onErrorChange(null)
                            },
                        ) { Text("取消") }
                        TextButton(
                            enabled = canRenameGroup(renameDraft, group.name, busy),
                            onClick = {
                                onBusyChange(true)
                                onErrorChange(null)
                                scope.launch {
                                    try {
                                        onRename(group.id, renameDraft.trim()).fold(
                                            onSuccess = {
                                                renamingId = null
                                                renameDraft = ""
                                            },
                                            onFailure = { onErrorChange(it.message ?: "重命名失败") },
                                        )
                                    } finally {
                                        onBusyChange(false)
                                    }
                                }
                            },
                        ) { Text("保存") }
                    }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "${group.name} · ${group.sessionIds.size} 个会话",
                        Modifier.weight(1f),
                    )
                    IconButton(
                        enabled = !busy && deletingId == null,
                        onClick = {
                            renamingId = group.id
                            renameDraft = group.name
                            armedDeleteId = null
                            onErrorChange(null)
                        },
                    ) {
                        Icon(
                            Icons.Filled.Edit,
                            contentDescription = "重命名${group.name}",
                        )
                    }
                    if (armedDeleteId == group.id) {
                        TextButton(
                            enabled = !busy && deletingId == null,
                            onClick = {
                                deletingId = group.id
                                onBusyChange(true)
                                onErrorChange(null)
                                scope.launch {
                                    try {
                                        onDelete(group.id).fold(
                                            onSuccess = { armedDeleteId = null },
                                            onFailure = {
                                                armedDeleteId = null
                                                onErrorChange(it.message ?: "删除分组失败")
                                            },
                                        )
                                    } finally {
                                        deletingId = null
                                        onBusyChange(false)
                                    }
                                }
                            },
                        ) {
                            Text(
                                if (deletingId == group.id) "删除中…" else "确认删除",
                                color = MaterialTheme.colorScheme.error,
                                style = PiType.footnote,
                            )
                        }
                    } else {
                        IconButton(
                            enabled = !busy && deletingId == null,
                            onClick = {
                                armedDeleteId = group.id
                                renamingId = null
                                renameDraft = ""
                                onErrorChange(null)
                            },
                        ) {
                            Icon(
                                Icons.Filled.Delete,
                                contentDescription = "删除${group.name}",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
        Text(
            "与网页共用分组和排序。点击会话右侧「分组」可移动；删除分组不会删除会话。合并和拖动排序暂用网页。",
            style = PiType.subhead,
        )
        OutlinedTextField(
            groupName,
            onGroupNameChange,
            label = { Text("新分组名") },
            enabled = !busy,
        )
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}
