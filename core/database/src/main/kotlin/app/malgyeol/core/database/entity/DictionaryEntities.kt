package app.malgyeol.core.database.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey

/** 자주 쓰는 단어. [folderId] 가 있으면 그 폴더의 녹음에만 쓴다. 폴더를 지워도 단어는 남아 모든 녹음에 쓰인다. */
@Entity(
    tableName = "dictionary_terms",
    foreignKeys = [
        ForeignKey(
            entity = FolderEntity::class,
            parentColumns = ["id"],
            childColumns = ["folder_id"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [Index("folder_id")],
)
data class DictionaryTermEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val text: String,
    @ColumnInfo(name = "folder_id") val folderId: Long?,
)

/** 단어의 발음이거나, 받아 적은 글에 단어 대신 적히는 말. 둘은 쓰임이 같아 가르지 않는다. */
@Entity(
    tableName = "dictionary_aliases",
    primaryKeys = ["term_id", "text"],
    foreignKeys = [
        ForeignKey(
            entity = DictionaryTermEntity::class,
            parentColumns = ["id"],
            childColumns = ["term_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class DictionaryAliasEntity(
    @ColumnInfo(name = "term_id") val termId: Long,
    val text: String,
)
