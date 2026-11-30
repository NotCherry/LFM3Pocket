package com.notcherry.lfm3pocket

import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Entity(tableName="conversations")
data class HistoryConversation @JvmOverloads constructor(
    @PrimaryKey val id:String,
    val title:String,
    val createdAt:Long,
    val updatedAt:Long,
    val summary:String? = null,
    val summarizedMessageCount:Long = 0,
) {
    init { require(id.isNotBlank() && createdAt>=0 && updatedAt>=0 && summarizedMessageCount>=0) }
}

@Entity(tableName="messages",foreignKeys=[ForeignKey(entity=HistoryConversation::class,
    parentColumns=["id"],childColumns=["conversationId"],onDelete=ForeignKey.CASCADE)],
    indices=[Index(value=["conversationId","sequence"],unique=true),Index(value=["turnId"],unique=true)])
data class HistoryMessage @JvmOverloads constructor(
    @PrimaryKey val id:String,
    val conversationId:String,
    val sequence:Long,
    val role:String,
    val text:String,
    val speechTranscript:String?,
    val createdAt:Long,
    val turnId:String?=null,
    val turnStatus:String="COMPLETED",
    val speechTranscriptStatus:String?=null,
    val mediaRef:String?=null,
    val reasoning:String?=null,
) {
    init {
        require(id.isNotBlank() && conversationId.isNotBlank() && sequence>=0 && createdAt>=0)
        require(role in setOf("user","assistant","system","tool"))
    }
}

@Fts4(
    contentEntity = HistoryMessage::class,
    tokenizer = FtsOptions.TOKENIZER_UNICODE61,
    tokenizerArgs = ["remove_diacritics=1"],
)
@Entity(tableName = "messages_fts")
data class HistoryMessageFts(
    val text: String,
    val speechTranscript: String?,
)

data class HistorySearchHit(
    val conversationId: String,
    val messageId: String,
    val conversationTitle: String,
    val conversationUpdatedAt: Long,
    val snippet: String,
)

@Entity(tableName="tool_outcomes",foreignKeys=[ForeignKey(entity=HistoryMessage::class,
    parentColumns=["id"],childColumns=["messageId"],onDelete=ForeignKey.CASCADE)],
    indices=[Index("messageId"),Index(value=["requestId"],unique=true)])
data class HistoryToolOutcome(
    @PrimaryKey val id:String,
    val messageId:String,
    val requestId:String,
    val tool:String,
    val argumentsJson:String,
    val succeeded:Boolean,
    val status:String,
    val resultText:String,
    val completedAt:Long,
) {
    init { require(id.isNotBlank() && messageId.isNotBlank() && requestId.isNotBlank() && completedAt>=0) }
}

@Dao
interface HistoryDao {
    @Insert fun insertConversation(value:HistoryConversation)
    @Query("SELECT * FROM conversations WHERE id=:id LIMIT 1") fun conversation(id:String):HistoryConversation?
    @Query("UPDATE conversations SET updatedAt=MAX(updatedAt,:time) WHERE id=:id") fun touchConversation(id:String,time:Long)
    @Query("UPDATE conversations SET summary=:summary, summarizedMessageCount=:count, updatedAt=MAX(updatedAt,:time) WHERE id=:id")
    fun updateSummary(id:String,summary:String?,count:Long,time:Long):Int
    @Insert fun insertMessage(value:HistoryMessage)
    @Query("SELECT MAX(sequence) FROM messages WHERE conversationId=:id") fun lastSequence(id:String):Long?
    @Query("SELECT * FROM messages WHERE turnId=:id LIMIT 1") fun messageForTurn(id:String):HistoryMessage?
    @Query("SELECT * FROM messages WHERE conversationId=:id AND role='assistant' ORDER BY sequence DESC LIMIT 1") fun latestAssistant(id:String):HistoryMessage?
    @Query("SELECT * FROM messages WHERE conversationId=:conversationId AND sequence=:sequence LIMIT 1")
    fun messageAt(conversationId:String,sequence:Long):HistoryMessage?
    @Query("UPDATE messages SET text=:text, reasoning=:reasoning, turnStatus=:status WHERE turnId=:turnId")
    fun updateTurn(turnId:String,text:String,reasoning:String?,status:String):Int
    @Query("UPDATE messages SET text=:text, reasoning=:reasoning WHERE turnId=:turnId")
    fun updateTurnText(turnId:String,text:String,reasoning:String?):Int
    @Query("UPDATE messages SET speechTranscript=:transcript, speechTranscriptStatus=:speechStatus WHERE id=:id")
    fun updateSpeech(id:String,transcript:String?,speechStatus:String?):Int
    @Query("SELECT DISTINCT conversationId FROM messages WHERE role='assistant' AND turnStatus='GENERATING' AND createdAt < :cutoffAt")
    fun generatingConversationIds(cutoffAt:Long):List<String>
    @Query("UPDATE messages SET turnStatus='INTERRUPTED', text=CASE WHEN length(trim(text))=0 THEN :placeholder ELSE text END WHERE role='assistant' AND turnStatus='GENERATING' AND createdAt < :cutoffAt")
    fun markGeneratingInterrupted(placeholder:String, cutoffAt:Long):Int
    @Insert fun insertToolOutcome(value:HistoryToolOutcome)
    @Query("SELECT * FROM tool_outcomes WHERE requestId=:id LIMIT 1") fun toolOutcome(id:String):HistoryToolOutcome?
    @Query("SELECT * FROM conversations ORDER BY updatedAt DESC,id ASC") fun conversations():List<HistoryConversation>
    @Query("SELECT * FROM messages WHERE conversationId=:id ORDER BY sequence ASC") fun messages(id:String):List<HistoryMessage>
    @Query("DELETE FROM conversations WHERE id=:id") fun deleteConversation(id:String):Int
    @Query("DELETE FROM conversations") fun deleteAllConversations():Int
    @Query("SELECT tool_outcomes.* FROM tool_outcomes INNER JOIN messages ON messages.id=tool_outcomes.messageId WHERE messages.conversationId=:id ORDER BY completedAt ASC,tool_outcomes.id ASC")
    fun toolOutcomes(id:String):List<HistoryToolOutcome>
    @Query(
        """
        SELECT m.conversationId AS conversationId,
               m.id AS messageId,
               c.title AS conversationTitle,
               c.updatedAt AS conversationUpdatedAt,
               snippet(messages_fts, -1, char(57344), char(57345), '…', 24) AS snippet
        FROM messages_fts
        JOIN messages AS m ON m.rowid = messages_fts.rowid
        JOIN conversations AS c ON c.id = m.conversationId
        WHERE messages_fts MATCH :match
        ORDER BY c.updatedAt DESC, m.sequence ASC
        LIMIT 100
        """,
    )
    fun searchMessages(match: String): List<HistorySearchHit>
    @Query("INSERT INTO messages_fts(messages_fts) VALUES('optimize')")
    fun optimizeMessagesFts()
}

@Database(
    entities=[HistoryConversation::class,HistoryMessage::class,HistoryMessageFts::class,HistoryToolOutcome::class],
    version=8,
    exportSchema=true,
)
abstract class HistoryDatabase:RoomDatabase() {
    abstract fun history():HistoryDao
    companion object {
        const val NAME="conversations.db"
        @Volatile private var instance:HistoryDatabase?=null
        @JvmField val MIGRATION_1_2:Migration=object:Migration(1,2){
            override fun migrate(db:SupportSQLiteDatabase){
                db.execSQL("CREATE TABLE IF NOT EXISTS `tool_outcomes` (`id` TEXT NOT NULL, `messageId` TEXT NOT NULL, `requestId` TEXT NOT NULL, `tool` TEXT NOT NULL, `argumentsJson` TEXT NOT NULL, `succeeded` INTEGER NOT NULL, `status` TEXT NOT NULL, `resultText` TEXT NOT NULL, `completedAt` INTEGER NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`messageId`) REFERENCES `messages`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_tool_outcomes_messageId` ON `tool_outcomes` (`messageId`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_tool_outcomes_requestId` ON `tool_outcomes` (`requestId`)")
            }
        }
        @JvmField val MIGRATION_2_3:Migration=object:Migration(2,3){
            override fun migrate(db:SupportSQLiteDatabase){
                db.execSQL("ALTER TABLE `messages` ADD COLUMN `turnId` TEXT")
                db.execSQL("ALTER TABLE `messages` ADD COLUMN `turnStatus` TEXT NOT NULL DEFAULT 'COMPLETED'")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_messages_turnId` ON `messages` (`turnId`)")
            }
        }
        @JvmField val MIGRATION_3_4:Migration=object:Migration(3,4){
            override fun migrate(db:SupportSQLiteDatabase){
                db.execSQL("ALTER TABLE `messages` ADD COLUMN `speechTranscriptStatus` TEXT")
            }
        }
        @JvmField val MIGRATION_4_5:Migration=object:Migration(4,5){
            override fun migrate(db:SupportSQLiteDatabase){
                db.execSQL("ALTER TABLE `messages` ADD COLUMN `mediaRef` TEXT")
            }
        }
        @JvmField val MIGRATION_5_6:Migration=object:Migration(5,6){
            override fun migrate(db:SupportSQLiteDatabase){
                db.execSQL("ALTER TABLE `conversations` ADD COLUMN `summary` TEXT")
                db.execSQL("ALTER TABLE `conversations` ADD COLUMN `summarizedMessageCount` INTEGER NOT NULL DEFAULT 0")
            }
        }
        @JvmField val MIGRATION_6_7:Migration=object:Migration(6,7){
            override fun migrate(db:SupportSQLiteDatabase){
                db.execSQL("ALTER TABLE `messages` ADD COLUMN `reasoning` TEXT")
            }
        }
        @JvmField val MIGRATION_7_8:Migration=object:Migration(7,8){
            override fun migrate(db:SupportSQLiteDatabase){
                db.execSQL(
                    "CREATE VIRTUAL TABLE IF NOT EXISTS `messages_fts` USING FTS4(" +
                        "`text` TEXT NOT NULL, `speechTranscript` TEXT, " +
                        "tokenize=unicode61 `remove_diacritics=1`, content=`messages`" +
                        ")",
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_messages_fts_BEFORE_UPDATE` " +
                        "BEFORE UPDATE ON `messages` BEGIN DELETE FROM `messages_fts` WHERE `docid`=OLD.`rowid`; END",
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_messages_fts_BEFORE_DELETE` " +
                        "BEFORE DELETE ON `messages` BEGIN DELETE FROM `messages_fts` WHERE `docid`=OLD.`rowid`; END",
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_messages_fts_AFTER_UPDATE` " +
                        "AFTER UPDATE ON `messages` BEGIN INSERT INTO `messages_fts`(`docid`, `text`, `speechTranscript`) " +
                        "VALUES (NEW.`rowid`, NEW.`text`, NEW.`speechTranscript`); END",
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_messages_fts_AFTER_INSERT` " +
                        "AFTER INSERT ON `messages` BEGIN INSERT INTO `messages_fts`(`docid`, `text`, `speechTranscript`) " +
                        "VALUES (NEW.`rowid`, NEW.`text`, NEW.`speechTranscript`); END",
                )
                db.execSQL("INSERT INTO `messages_fts`(`messages_fts`) VALUES ('rebuild')")
            }
        }
        @JvmStatic fun get(context:Context):HistoryDatabase=instance ?: synchronized(this){
            instance ?: Room.databaseBuilder(context.applicationContext,HistoryDatabase::class.java,NAME)
                .addMigrations(
                    MIGRATION_1_2,MIGRATION_2_3,MIGRATION_3_4,MIGRATION_4_5,MIGRATION_5_6,MIGRATION_6_7,MIGRATION_7_8,
                ).build().also { instance=it }
        }
    }
}
