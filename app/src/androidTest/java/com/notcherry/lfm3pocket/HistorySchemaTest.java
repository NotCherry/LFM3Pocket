package com.notcherry.lfm3pocket;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteConstraintException;
import androidx.room.Room;
import androidx.room.testing.MigrationTestHelper;
import androidx.sqlite.db.SupportSQLiteDatabase;
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import java.util.*;
import static org.junit.Assert.*;

public final class HistorySchemaTest {
    private static final String DB="history-migration-test";
    private final Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
    @Rule public final MigrationTestHelper migrations=new MigrationTestHelper(
            InstrumentationRegistry.getInstrumentation(),HistoryDatabase.class.getCanonicalName(),
            new FrameworkSQLiteOpenHelperFactory());
    private HistoryDatabase db;
    @After public void close(){if(db!=null)db.close();context.deleteDatabase(DB);context.deleteDatabase("history-reopen-test");}
    private HistoryMessage message(String id,long sequence,String transcript){
        return new HistoryMessage(id,"conversation",sequence,"user","Wiadomość "+sequence,transcript,100-sequence);
    }
    private HistoryToolOutcome outcome(String id,String message,String request){
        return new HistoryToolOutcome(id,message,request,"set_alarm","{\"hour\":7,\"minute\":30}",false,"DECLINED","User declined",200);
    }
    @Test public void freshDatabaseOrdersMessagesAndEnforcesRelationsWithoutReplacement(){
        db=Room.inMemoryDatabaseBuilder(context,HistoryDatabase.class).build();HistoryDao dao=db.history();
        dao.insertConversation(new HistoryConversation("conversation","Test",10,20));
        dao.insertMessage(message("third",2,null));dao.insertMessage(message("first",0,"niebieski kot"));dao.insertMessage(message("second",1,null));
        List<HistoryMessage> messages=dao.messages("conversation");
        assertEquals(Arrays.asList("first","second","third"),Arrays.asList(messages.get(0).getId(),messages.get(1).getId(),messages.get(2).getId()));
        assertEquals("niebieski kot",messages.get(0).getSpeechTranscript());
        assertThrows(SQLiteConstraintException.class,()->dao.insertMessage(message("duplicate-position",0,null)));
        assertThrows(SQLiteConstraintException.class,()->dao.insertMessage(new HistoryMessage("orphan","missing",0,"assistant","x",null,100)));
        dao.insertToolOutcome(outcome("tool","second","request"));
        assertThrows(SQLiteConstraintException.class,()->dao.insertToolOutcome(outcome("replayed","third","request")));
        assertFalse(dao.toolOutcomes("conversation").get(0).getSucceeded());
        assertEquals(1,dao.deleteConversation("conversation"));assertTrue(dao.messages("conversation").isEmpty());
        try(Cursor count=db.getOpenHelper().getReadableDatabase().query("SELECT COUNT(*) FROM tool_outcomes")){assertTrue(count.moveToFirst());assertEquals(0,count.getInt(0));}
    }
    @Test public void migrationRetainsOrderedTextAndSpeechThenAcceptsStructuredOutcomes()throws Exception{
        SupportSQLiteDatabase old=migrations.createDatabase(DB,1);
        old.execSQL("INSERT INTO conversations VALUES ('conversation','Zażółć 🐈',10,20)");
        old.execSQL("INSERT INTO messages (id,conversationId,sequence,role,text,speechTranscript,createdAt) VALUES ('second','conversation',1,'assistant','Odpowiedź',NULL,5)");
        old.execSQL("INSERT INTO messages (id,conversationId,sequence,role,text,speechTranscript,createdAt) VALUES ('first','conversation',0,'user','Pytanie','niebieski kot',50)");old.close();
        migrations.runMigrationsAndValidate(DB,10,true,HistoryDatabase.MIGRATION_1_2,HistoryDatabase.MIGRATION_2_3,HistoryDatabase.MIGRATION_3_4,HistoryDatabase.MIGRATION_4_5,HistoryDatabase.MIGRATION_5_6,HistoryDatabase.MIGRATION_6_7,HistoryDatabase.MIGRATION_7_8,HistoryDatabase.MIGRATION_8_9,HistoryDatabase.MIGRATION_9_10).close();
        db=Room.databaseBuilder(context,HistoryDatabase.class,DB).addMigrations(HistoryDatabase.MIGRATION_1_2,HistoryDatabase.MIGRATION_2_3,HistoryDatabase.MIGRATION_3_4,HistoryDatabase.MIGRATION_4_5,HistoryDatabase.MIGRATION_5_6,HistoryDatabase.MIGRATION_6_7,HistoryDatabase.MIGRATION_7_8,HistoryDatabase.MIGRATION_8_9,HistoryDatabase.MIGRATION_9_10).build();
        assertEquals("Zażółć 🐈",db.history().conversations().get(0).getTitle());
        List<HistoryMessage> messages=db.history().messages("conversation");assertEquals("first",messages.get(0).getId());
        assertEquals("niebieski kot",messages.get(0).getSpeechTranscript());assertEquals("second",messages.get(1).getId());
        assertEquals("COMPLETED",messages.get(0).getTurnStatus());
        assertNull(messages.get(0).getSpeechTranscriptStatus());
        assertNull(messages.get(1).getReasoning());
        HistoryConversation conversation=db.history().conversation("conversation");
        assertNotNull(conversation);
        assertNull(conversation.getSummary());
        assertEquals(0L,conversation.getSummarizedMessageCount());
        db.history().insertToolOutcome(outcome("tool","second","request"));assertEquals("DECLINED",db.history().toolOutcomes("conversation").get(0).getStatus());
    }
    @Test public void privateDatabaseReopenRetainsRecordsAndDeterministicConversationOrder(){
        String name="history-reopen-test";
        db=Room.databaseBuilder(context,HistoryDatabase.class,name).addMigrations(HistoryDatabase.MIGRATION_1_2,HistoryDatabase.MIGRATION_2_3,HistoryDatabase.MIGRATION_3_4,HistoryDatabase.MIGRATION_4_5,HistoryDatabase.MIGRATION_5_6,HistoryDatabase.MIGRATION_6_7,HistoryDatabase.MIGRATION_7_8,HistoryDatabase.MIGRATION_8_9,HistoryDatabase.MIGRATION_9_10).build();
        db.history().insertConversation(new HistoryConversation("b","Second",0,20));
        db.history().insertConversation(new HistoryConversation("a","First",0,20));
        db.history().insertMessage(new HistoryMessage("voice-user","a",0,"user","Summarize recording",null,10,null,"COMPLETED","UNAVAILABLE",null,null));
        db.history().insertMessage(new HistoryMessage("reasoned-assistant","a",1,"assistant","Done",null,12,"turn-r","COMPLETED",null,null,"Step 1: verify"));
        db.history().updateSummary("a","Earlier turns summarized",1L,30L);db.close();
        db=Room.databaseBuilder(context,HistoryDatabase.class,name).addMigrations(HistoryDatabase.MIGRATION_1_2,HistoryDatabase.MIGRATION_2_3,HistoryDatabase.MIGRATION_3_4,HistoryDatabase.MIGRATION_4_5,HistoryDatabase.MIGRATION_5_6,HistoryDatabase.MIGRATION_6_7,HistoryDatabase.MIGRATION_7_8,HistoryDatabase.MIGRATION_8_9,HistoryDatabase.MIGRATION_9_10).build();
        assertEquals("a",db.history().conversations().get(0).getId());assertEquals("b",db.history().conversations().get(1).getId());
        assertEquals("UNAVAILABLE",db.history().messages("a").get(0).getSpeechTranscriptStatus());
        assertEquals("Step 1: verify",db.history().messages("a").get(1).getReasoning());
        HistoryConversation a=db.history().conversation("a");
        assertNotNull(a);
        assertEquals("Earlier turns summarized",a.getSummary());
        assertEquals(1L,a.getSummarizedMessageCount());
        assertTrue(context.getDatabasePath(name).getAbsolutePath().startsWith(context.getDataDir().getAbsolutePath()+"/"));
    }
    @Test public void migrationIndexesExistingMessagesForFtsSearch()throws Exception{
        SupportSQLiteDatabase old=migrations.createDatabase(DB,7);
        old.execSQL("INSERT INTO conversations VALUES ('conversation','Needle title',10,20,NULL,0)");
        old.execSQL("INSERT INTO messages (id,conversationId,sequence,role,text,speechTranscript,createdAt,turnStatus) VALUES ('needle','conversation',0,'user','Find this needle',NULL,5,'COMPLETED')");
        old.execSQL("INSERT INTO messages (id,conversationId,sequence,role,text,speechTranscript,createdAt,turnStatus) VALUES ('speech','conversation',1,'user','Other','blue speech haystack',6,'COMPLETED')");
        old.execSQL("INSERT INTO messages (id,conversationId,sequence,role,text,speechTranscript,createdAt,turnStatus) VALUES ('polish','conversation',2,'user','Zażółć 🐈',NULL,7,'COMPLETED')");
        old.close();
        migrations.runMigrationsAndValidate(DB,10,true,HistoryDatabase.MIGRATION_1_2,HistoryDatabase.MIGRATION_2_3,HistoryDatabase.MIGRATION_3_4,HistoryDatabase.MIGRATION_4_5,HistoryDatabase.MIGRATION_5_6,HistoryDatabase.MIGRATION_6_7,HistoryDatabase.MIGRATION_7_8,HistoryDatabase.MIGRATION_8_9,HistoryDatabase.MIGRATION_9_10).close();
        db=Room.databaseBuilder(context,HistoryDatabase.class,DB).addMigrations(HistoryDatabase.MIGRATION_1_2,HistoryDatabase.MIGRATION_2_3,HistoryDatabase.MIGRATION_3_4,HistoryDatabase.MIGRATION_4_5,HistoryDatabase.MIGRATION_5_6,HistoryDatabase.MIGRATION_6_7,HistoryDatabase.MIGRATION_7_8,HistoryDatabase.MIGRATION_8_9,HistoryDatabase.MIGRATION_9_10).build();
        assertEquals(1,new HistoryRepository(db).searchMessages("needle").size());
        assertEquals("needle",new HistoryRepository(db).searchMessages("needle").get(0).getMessageId());
        assertEquals(1,new HistoryRepository(db).searchMessages("haystack").size());
        assertEquals("speech",new HistoryRepository(db).searchMessages("haystack").get(0).getMessageId());
        assertEquals("polish",new HistoryRepository(db).searchMessages("zazolc").get(0).getMessageId());
        assertEquals("polish",new HistoryRepository(db).searchMessages("ZAŻÓŁĆ").get(0).getMessageId());
    }
    @Test public void deleteAllConversationsCascadesMessagesAndToolOutcomes(){
        db=Room.inMemoryDatabaseBuilder(context,HistoryDatabase.class).build();HistoryDao dao=db.history();
        dao.insertConversation(new HistoryConversation("first","First",1,1));
        dao.insertConversation(new HistoryConversation("second","Second",2,2));
        dao.insertMessage(new HistoryMessage("message-1","first",0,"assistant","Answer",null,1,"turn-1","COMPLETED"));
        dao.insertMessage(new HistoryMessage("message-2","second",0,"assistant","Answer",null,2,"turn-2","COMPLETED"));
        dao.insertToolOutcome(outcome("outcome-1","message-1","request-1"));
        dao.insertToolOutcome(outcome("outcome-2","message-2","request-2"));

        assertEquals(2,dao.deleteAllConversations());
        assertTrue(dao.conversations().isEmpty());
        assertTrue(dao.messages("first").isEmpty());assertTrue(dao.messages("second").isEmpty());
        assertTrue(dao.toolOutcomes("first").isEmpty());assertTrue(dao.toolOutcomes("second").isEmpty());
    }

    @Test public void migration8To9OnEmptyDatabaseCreatesLedgerTable()throws Exception{
        migrations.createDatabase(DB,8).close();
        migrations.runMigrationsAndValidate(DB,10,true,HistoryDatabase.MIGRATION_8_9,HistoryDatabase.MIGRATION_9_10).close();
        db=Room.databaseBuilder(context,HistoryDatabase.class,DB).addMigrations(HistoryDatabase.MIGRATION_8_9,HistoryDatabase.MIGRATION_9_10).build();
        assertTrue(db.history().ledgerEntries("missing").isEmpty());
    }
    @Test public void migration8To9KeepsLegacyConversationSummaryAndBackfillsLedger()throws Exception{
        SupportSQLiteDatabase old=migrations.createDatabase(DB,8);
        old.execSQL("INSERT INTO conversations VALUES ('conversation','Legacy',10,20,'Earlier summary',2)");
        old.execSQL("INSERT INTO messages (id,conversationId,sequence,role,text,speechTranscript,createdAt,turnStatus) VALUES ('u1','conversation',0,'user','apple pie recipe',NULL,11,'COMPLETED')");
        old.execSQL("INSERT INTO messages (id,conversationId,sequence,role,text,speechTranscript,createdAt,turnStatus) VALUES ('a1','conversation',1,'assistant','Here you go',NULL,12,'COMPLETED')");
        old.execSQL("INSERT INTO messages (id,conversationId,sequence,role,text,speechTranscript,createdAt,turnStatus) VALUES ('u2','conversation',2,'user','Listen to this recording and answer.','brownie recipe',13,'COMPLETED')");
        old.close();
        migrations.runMigrationsAndValidate(DB,10,true,HistoryDatabase.MIGRATION_8_9,HistoryDatabase.MIGRATION_9_10).close();
        db=Room.databaseBuilder(context,HistoryDatabase.class,DB).addMigrations(HistoryDatabase.MIGRATION_8_9,HistoryDatabase.MIGRATION_9_10).build();
        HistoryConversation conversation=db.history().conversation("conversation");
        assertNotNull(conversation);
        assertEquals("Earlier summary",conversation.getSummary());
        assertEquals(2L,conversation.getSummarizedMessageCount());
        // Backfill is deterministic and idempotent; voice placeholder uses the transcript.
        HistoryRepository repository=new HistoryRepository(db);
        List<RequestLedger.Entry> entries=repository.ledgerEntries("conversation");
        assertEquals(2,entries.size());
        assertEquals("REQ-1",entries.get(0).getId());
        assertEquals("apple pie recipe",entries.get(0).getText());
        assertEquals("brownie recipe",entries.get(1).getText());
        assertEquals(entries,repository.ledgerEntries("conversation"));
        // Ledger dies with the conversation (FK cascade both ways).
        assertEquals(1,db.history().deleteConversation("conversation"));
        assertTrue(db.history().ledgerEntries("conversation").isEmpty());
    }

    @Test public void migration9To10CreatesSceneObservationsWithCascade()throws Exception{
        SupportSQLiteDatabase old=migrations.createDatabase(DB,9);
        old.execSQL("INSERT INTO conversations VALUES ('conversation','Scene',10,20,NULL,0)");
        old.close();
        migrations.runMigrationsAndValidate(DB,10,true,HistoryDatabase.MIGRATION_9_10).close();
        db=Room.databaseBuilder(context,HistoryDatabase.class,DB).addMigrations(HistoryDatabase.MIGRATION_9_10).build();
        assertTrue(db.sceneLedger().observations("conversation").isEmpty());
        db.sceneLedger().insertObservation(new SceneObservation(
            "conversation/OBS-1","conversation","session",1L,100L,"SCENE","a desk","[]",
            0.9,42L,null,false,1000L));
        assertEquals(1,db.sceneLedger().observations("conversation").size());
        assertEquals("OBS-1",db.sceneLedger().observations("conversation").get(0).getObsId());
        assertEquals(1,db.history().deleteConversation("conversation"));
        assertTrue(db.sceneLedger().observations("conversation").isEmpty());
    }
}
