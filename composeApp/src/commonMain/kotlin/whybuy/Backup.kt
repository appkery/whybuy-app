package whybuy

import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable

/**
 * 다른 컴퓨터로 옮길 수 있는 내용. API 키는 컴퓨터 밖으로 내보내지 않는다.
 * IRP 상품에 적은 이유는 상품의 id로 이어지므로 IRP도 함께 담는다.
 */
@Serializable
data class Backup(
    val createdOn: LocalDate,
    val memos: List<Memo>,
    val pensions: List<PensionAccount>,
)

/** 백업 파일을 고르고 읽고 쓴다. 내용은 사용자가 정한 암호로 암호화한다. */
interface BackupFiles {
    /** 저장할 곳을 묻고 저장한 파일 이름을 돌려준다. 취소하면 null이다. */
    suspend fun save(backup: Backup, password: String): String?
    /** 열 파일을 묻는다. 취소하면 null이다. */
    suspend fun choose(): BackupFile?
}

interface BackupFile {
    val name: String
    /** 암호가 틀리거나 백업 파일이 아니면 이유를 담은 예외를 던진다. */
    suspend fun open(password: String): Backup
}

const val MIN_BACKUP_PASSWORD = 8

enum class BackupTab(val label: String) { SAVE("백업 만들기"), RESTORE("복원하기") }

/** 백업에 있는 것 가운데 이 컴퓨터에 없는 것과, 있지만 내용이 다른 것. */
data class BackupDifference(
    val newMemos: List<Memo>,
    val changedMemos: List<Memo>,
    val newPensions: List<PensionAccount>,
    val changedPensions: List<PensionAccount>,
) {
    val hasNew get() = newMemos.isNotEmpty() || newPensions.isNotEmpty()
    val hasChanged get() = changedMemos.isNotEmpty() || changedPensions.isNotEmpty()
}

fun Backup.compareWith(currentMemos: Map<String, Memo>, currentPensions: List<PensionAccount>): BackupDifference {
    val institutions = currentPensions.associateBy { it.institution }
    return BackupDifference(
        newMemos = memos.filter { it.key !in currentMemos },
        changedMemos = memos.filter { memo -> currentMemos[memo.key]?.let { it.text != memo.text } == true },
        newPensions = pensions.filter { it.institution !in institutions },
        changedPensions = pensions.filter { pension -> institutions[pension.institution]?.let { it != pension } == true },
    )
}
