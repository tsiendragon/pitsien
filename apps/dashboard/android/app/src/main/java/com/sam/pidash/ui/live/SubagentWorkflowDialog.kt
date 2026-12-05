package com.sam.pidash.ui.live

import androidx.compose.runtime.Composable
import com.sam.pidash.data.remote.LiveSubagentWorkflow

/**
 * Kept menu entry: the session menu and the status bar used to open an `AlertDialog` here.
 *
 * Both now open the same [WorkSummarySheet] as the conversation's summary line, so one job is
 * never described differently depending on which door the reader used. The name stays so the
 * existing call sites (and their read-only contract) read the same.
 */
@Composable
internal fun SubagentWorkflowDialog(
    work: LiveSubagentWorkflow,
    stale: Boolean,
    onDismiss: () -> Unit,
) {
    WorkSummarySheet(work = work, stale = stale, onDismiss = onDismiss)
}
