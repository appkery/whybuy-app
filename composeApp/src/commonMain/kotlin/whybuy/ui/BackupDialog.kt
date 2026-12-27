package whybuy.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import whybuy.AppState
import whybuy.Backup
import whybuy.BackupDifference
import whybuy.BackupFile
import whybuy.BackupFiles
import whybuy.BackupTab
import whybuy.MIN_BACKUP_PASSWORD
import whybuy.formatDate

/** 버튼 하나로 시작하는 작업의 진행 상태와 결과. */
private class Task {
    var running by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
    var failed by mutableStateOf(false)

    fun clear() {
        message = null
        failed = false
    }

    /** 결과로 보여줄 말을 돌려주는 [block]을 실행한다. */
    suspend fun run(block: suspend () -> String?) {
        running = true
        clear()
        try {
            message = block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = true
            message = e.message ?: "끝내지 못했습니다."
        } finally {
            running = false
        }
    }
}

@Composable
fun BackupDialog(state: AppState, files: BackupFiles, tab: BackupTab) {
    val task = remember { Task() }
    AlertDialog(
        onDismissRequest = { if (!task.running) state.closeBackup() },
        title = { Text("메모 백업과 복원", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                FilterTabs(BackupTab.entries, tab, { it.label }) {
                    if (!task.running && it != tab) {
                        task.clear()
                        state.openBackup(it)
                    }
                }
                when (tab) {
                    BackupTab.SAVE -> SaveBackup(state, files, task)
                    BackupTab.RESTORE -> RestoreBackup(state, files, task)
                }
                task.message?.let {
                    Text(it, color = if (task.failed) MaterialTheme.colorScheme.error else Palette.ink)
                }
            }
        },
        confirmButton = { OutlineButton("닫기", state::closeBackup, enabled = !task.running) },
        shape = Rounded,
        containerColor = Palette.surface,
    )
}

@Composable
private fun SaveBackup(state: AppState, files: BackupFiles, task: Task) {
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var repeated by remember { mutableStateOf("") }
    Text(
        "메모와 직접 적은 IRP를 파일 하나에 담습니다. 증권사와 거래소의 키는 담지 않습니다.",
        color = Palette.muted,
    )
    KeyField("백업 암호 (${MIN_BACKUP_PASSWORD}자 이상)", password) { password = it }
    KeyField("백업 암호 다시 입력", repeated) { repeated = it }
    if (repeated.isNotEmpty() && repeated != password) Caption("두 암호가 다릅니다.", failed = true)
    else Caption("암호를 잊으면 백업을 열 수 없습니다. 앱은 암호를 저장하지 않습니다.")
    PrimaryButton(
        if (task.running) "저장하는 중" else "백업 파일 저장",
        onClick = {
            scope.launch {
                task.run {
                    files.save(state.createBackup(), password)?.let {
                        password = ""
                        repeated = ""
                        "$it 파일로 저장했습니다. 다른 컴퓨터나 USB에도 복사해 두세요."
                    }
                }
            }
        },
        modifier = Modifier.fillMaxWidth(),
        enabled = !task.running && password.length >= MIN_BACKUP_PASSWORD && password == repeated,
        height = 40.dp,
    )
}

@Composable
private fun RestoreBackup(state: AppState, files: BackupFiles, task: Task) {
    val scope = rememberCoroutineScope()
    var file by remember { mutableStateOf<BackupFile?>(null) }
    var password by remember { mutableStateOf("") }
    var opened by remember { mutableStateOf<Pair<Backup, BackupDifference>?>(null) }
    var replace by remember { mutableStateOf(false) }

    Text("백업 파일의 메모와 IRP를 이 컴퓨터에 더합니다. 이 컴퓨터에만 있는 것은 그대로 둡니다.", color = Palette.muted)
    OutlineButton(
        file?.name ?: "백업 파일 고르기",
        onClick = {
            scope.launch {
                task.run {
                    files.choose()?.let {
                        file = it
                        password = ""
                        opened = null
                        replace = false
                    }
                    null
                }
            }
        },
        modifier = Modifier.fillMaxWidth(),
        enabled = !task.running,
        height = 40.dp,
    )
    val chosen = file ?: return
    val current = opened
    if (current == null) {
        KeyField("백업 암호", password) { password = it }
        PrimaryButton(
            if (task.running) "여는 중" else "열기",
            onClick = {
                scope.launch {
                    task.run {
                        val backup = chosen.open(password)
                        opened = backup to state.compareBackup(backup)
                        password = ""
                        null
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = !task.running && password.isNotEmpty(),
            height = 40.dp,
        )
        return
    }

    val (backup, difference) = current
    Text("${formatDate(backup.createdOn)}에 만든 백업입니다. ${count(backup.memos.size, backup.pensions.size)}가 들어 있습니다.")
    if (!difference.hasNew && !difference.hasChanged) {
        Caption("모두 이 컴퓨터에 있는 내용과 같아 복원할 것이 없습니다.")
        return
    }
    if (difference.hasNew) Caption("이 컴퓨터에 없는 ${count(difference.newMemos.size, difference.newPensions.size)}를 더합니다.")
    if (difference.hasChanged) RadioGroup(
        "내용이 다른 ${count(difference.changedMemos.size, difference.changedPensions.size)}",
        listOf(false, true), replace,
        { if (it) "백업 내용으로 바꾸기" else "이 컴퓨터 내용 유지" },
    ) { replace = it }
    PrimaryButton(
        "복원",
        onClick = {
            scope.launch {
                task.run {
                    state.restore(backup, replace)
                    file = null
                    opened = null
                    val memos = difference.newMemos.size + if (replace) difference.changedMemos.size else 0
                    val pensions = difference.newPensions.size + if (replace) difference.changedPensions.size else 0
                    "${count(memos, pensions)}를 복원했습니다."
                }
            }
        },
        modifier = Modifier.fillMaxWidth(),
        enabled = !task.running && (difference.hasNew || replace),
        height = 40.dp,
    )
}

/** "메모 3개와 IRP 1개". 없는 것은 뺀다. */
private fun count(memos: Int, pensions: Int) =
    listOf("메모" to memos, "IRP" to pensions).filter { it.second > 0 }.joinToString("와 ") { "${it.first} ${it.second}개" }

@Composable
private fun Caption(text: String, failed: Boolean = false) = Text(
    text,
    color = if (failed) MaterialTheme.colorScheme.error else Palette.muted,
    style = MaterialTheme.typography.bodySmall,
)
