package dev.vision.meet.storage

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.Update
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import dev.vision.meet.Fact
import dev.vision.meet.FactType
import dev.vision.meet.Meeting
import dev.vision.meet.Turn

@Entity(tableName = "meetings", primaryKeys = ["id"])
internal data class SessionRow(@Embedded val meeting: Meeting)

// A timestamp list stays on its own utterance. Evidence links below use real foreign keys.
internal class WordTimes {
    @TypeConverter
    fun encode(ms: List<Long>): String = ms.joinToString(",")

    @TypeConverter
    fun decode(raw: String): List<Long> =
        if (raw.isEmpty()) emptyList() else raw.split(',').map { it.toLong() }
}

@Entity(
    tableName = "turns",
    primaryKeys = ["meetingId", "id"],
    foreignKeys = [ForeignKey(
        entity = SessionRow::class, parentColumns = ["id"], childColumns = ["meetingId"],
        onDelete = ForeignKey.CASCADE
    )]
)
internal data class TurnRow(val meetingId: String, @Embedded val turn: Turn)

@Entity(
    tableName = "facts",
    primaryKeys = ["meetingId", "id"],
    foreignKeys = [ForeignKey(
        entity = SessionRow::class, parentColumns = ["id"], childColumns = ["meetingId"],
        onDelete = ForeignKey.CASCADE
    )]
)
internal data class FactRow(
    val meetingId: String,
    val id: Long,
    val position: Int,
    val type: FactType,
    val text: String,
    val owner: String?,
    val due: String?,
    val review: Boolean,
    val edited: Boolean,
    // Keep the source wording separate from any user-edited display text.
    val sourceText: String,
    val sourceSignature: String?
) {
    fun toFact(evidence: List<Long>) = Fact(id, type, text, evidence, owner, due, review)

    companion object {
        fun from(meetingId: String, position: Int, fact: Fact, edited: Boolean,
                 sourceText: String = fact.text, sourceSignature: String? = null) = FactRow(
            meetingId, fact.id, position, fact.type, fact.text, fact.owner,
            fact.due, fact.review, edited, sourceText, sourceSignature
        )
    }
}

// Composite keys prevent a citation from resolving to a different meeting's turn.
@Entity(
    tableName = "evidence",
    primaryKeys = ["meetingId", "factId", "position"],
    foreignKeys = [
        ForeignKey(
            entity = FactRow::class, parentColumns = ["meetingId", "id"],
            childColumns = ["meetingId", "factId"], onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = TurnRow::class, parentColumns = ["meetingId", "id"],
            childColumns = ["meetingId", "turnId"], onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["meetingId", "turnId"])]
)
internal data class EvidenceRow(
    val meetingId: String, val factId: Long, val position: Int, val turnId: Long
)

@Entity(
    tableName = "aliases",
    primaryKeys = ["meetingId", "speaker"],
    foreignKeys = [ForeignKey(
        entity = SessionRow::class, parentColumns = ["id"], childColumns = ["meetingId"],
        onDelete = ForeignKey.CASCADE
    )]
)
internal data class AliasRow(val meetingId: String, val speaker: String, val name: String)

// Before/after values are private content and never sent to diagnostics or Logcat.
@Entity(
    tableName = "feedback",
    indices = [Index(value = ["meetingId"])],
    foreignKeys = [ForeignKey(
        entity = SessionRow::class, parentColumns = ["id"], childColumns = ["meetingId"],
        onDelete = ForeignKey.CASCADE
    )]
)
internal data class FeedbackRow(
    val meetingId: String, val kind: String, val target: String, val previous: String?,
    val replacement: String?, val timeMs: Long = System.currentTimeMillis(),
    val sourceTarget: String? = null,
    @PrimaryKey(autoGenerate = true) val seq: Long = 0L
)

@Entity(
    tableName = "traces",
    indices = [Index(value = ["meetingId", "seq"])],
    foreignKeys = [ForeignKey(
        entity = SessionRow::class, parentColumns = ["id"], childColumns = ["meetingId"],
        onDelete = ForeignKey.CASCADE
    )]
)
internal data class TraceRow(
    val meetingId: String, val event: String, val value: Long,
    val timeMs: Long = System.currentTimeMillis(),
    @PrimaryKey(autoGenerate = true) val seq: Long = 0L
)

@Dao
internal interface MinutesDao {
    // REPLACE would delete the parent and silently cascade every checkpoint's children.
    @Upsert suspend fun save(row: SessionRow)

    @Query("SELECT * FROM meetings ORDER BY startedAt DESC, id")
    suspend fun recent(): List<SessionRow>

    @Query("SELECT * FROM meetings WHERE id = :id")
    suspend fun session(id: String): SessionRow?

    @Query("DELETE FROM meetings WHERE id = :id")
    suspend fun delete(id: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun append(row: TurnRow)

    @Insert suspend fun insertTurns(rows: List<TurnRow>)
    @Insert suspend fun insertFacts(rows: List<FactRow>)
    @Insert suspend fun insertLinks(rows: List<EvidenceRow>)
    @Update suspend fun edit(row: FactRow)

    @Query("DELETE FROM facts WHERE meetingId = :id")
    suspend fun clearFacts(id: String)

    @Query("DELETE FROM facts WHERE meetingId = :id AND id = :factId")
    suspend fun deleteFact(id: String, factId: Long)

    @Query("DELETE FROM turns WHERE meetingId = :id")
    suspend fun clearTurns(id: String)

    @Query("SELECT * FROM turns WHERE meetingId = :id ORDER BY startMs, id")
    suspend fun turns(id: String): List<TurnRow>

    @Query("SELECT * FROM facts WHERE meetingId = :id ORDER BY position")
    suspend fun facts(id: String): List<FactRow>

    @Query("SELECT * FROM evidence WHERE meetingId = :id ORDER BY factId, position")
    suspend fun links(id: String): List<EvidenceRow>

    @Upsert suspend fun saveAlias(alias: AliasRow)

    @Query("SELECT * FROM aliases WHERE meetingId = :id ORDER BY speaker")
    suspend fun aliases(id: String): List<AliasRow>

    @Query("DELETE FROM aliases WHERE meetingId = :id AND speaker = :speaker")
    suspend fun removeAlias(id: String, speaker: String)

    @Insert suspend fun recordFeedback(row: FeedbackRow)
    @Insert suspend fun recordTrace(row: TraceRow)

    @Query("SELECT target FROM feedback WHERE meetingId = :id AND kind = 'REJECT' " +
        "UNION SELECT sourceTarget FROM feedback WHERE meetingId = :id AND kind = 'REJECT' " +
        "AND sourceTarget IS NOT NULL")
    suspend fun rejections(id: String): List<String>

    @Query("SELECT DISTINCT target FROM feedback WHERE meetingId = :id AND kind = 'NOTE_SKIP'")
    suspend fun skippedNotes(id: String): List<String>

    // seq is the insertion order even if the system clock changes between ratings.
    @Query("SELECT * FROM feedback WHERE seq IN (" +
        "SELECT MAX(seq) FROM feedback WHERE meetingId = :id AND kind IN (" +
        "'TRANSCRIPT_UP','TRANSCRIPT_DOWN','TRANSCRIPT_CORRECTED','TRANSCRIPT_SKIP') GROUP BY target)")
    suspend fun transcriptFeedback(id: String): List<FeedbackRow>

    // Preserve one measurement per startup stage across a long meeting, even when
    // periodic lag samples alone exceed the 256-event limit. Retries cannot fill the reserve.
    @Query("DELETE FROM traces WHERE meetingId = :id AND seq IN (" +
        "SELECT seq FROM traces WHERE meetingId = :id ORDER BY (seq IN (" +
        "SELECT MAX(seq) FROM traces WHERE meetingId = :id AND event IN (" +
        "'FIRST_AUDIO_MS','STT_LOAD_MS','STT_START_LAG_MS','FIRST_INPUT_MS','FIRST_TEXT_MS') " +
        "GROUP BY event)) DESC, seq DESC LIMIT -1 OFFSET 256)")
    suspend fun trimTraces(id: String)

    @Query("SELECT * FROM traces WHERE meetingId = :id ORDER BY seq DESC LIMIT 256")
    suspend fun traces(id: String): List<TraceRow>
}

@Database(
    entities = [
        SessionRow::class, TurnRow::class, FactRow::class, EvidenceRow::class,
        AliasRow::class, FeedbackRow::class, TraceRow::class
    ],
    version = 2,
    exportSchema = true
)
@TypeConverters(WordTimes::class)
internal abstract class MinutesDatabase : RoomDatabase() {
    abstract fun queries(): MinutesDao

    companion object {
        private val migration1To2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Historical overlap flags have no participant evidence. Leave the new field null.
                db.execSQL("ALTER TABLE turns ADD COLUMN overlapVoices TEXT")
            }
        }

        fun open(context: Context, name: String = "minutes.db"): MinutesDatabase {
            val factory = object : SupportSQLiteOpenHelper.Factory {
                override fun create(configuration: SupportSQLiteOpenHelper.Configuration):
                    SupportSQLiteOpenHelper {
                    val privateConfig = SupportSQLiteOpenHelper.Configuration
                        .builder(configuration.context)
                        .name(configuration.name)
                        .callback(configuration.callback)
                        .noBackupDirectory(true)
                        .build()
                    return FrameworkSQLiteOpenHelperFactory().create(privateConfig)
                }
            }
            return Room.databaseBuilder(context.applicationContext, MinutesDatabase::class.java, name)
                .addMigrations(migration1To2)
                .openHelperFactory(factory)
                .build()
        }
    }
}
