package com.notcherry.lfm3pocket;

import android.content.Context;
import androidx.room.Room;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.Arrays;
import java.util.List;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class HistoryRepositoryTest {
    private final Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
    private HistoryDatabase db;
    @After public void close(){if(db!=null)db.close();}

    @Test public void completeTurnAtomicallyStoresConversationMessagesSpeechAndToolResult(){
        db=Room.inMemoryDatabaseBuilder(context,HistoryDatabase.class).build();
        HistoryRepository repository=new HistoryRepository(db);
        HistoryRepository.ToolExecution action=new HistoryRepository.ToolExecution(
                "request-1","set_alarm","{\"hour\":7,\"minute\":30}",false,"DECLINED","User declined",130);
        HistoryRepository.Turn turn=new HistoryRepository.Turn(
                "turn-1","conversation-1","Morning","Set an alarm","I can prepare that.",
                "set an alarm",HistoryRepository.Status.COMPLETED,100,action,"AVAILABLE");

        assertTrue(repository.completeTurn(turn));
        List<HistoryMessage> messages=db.history().messages("conversation-1");
        assertEquals(Arrays.asList("user","assistant"),Arrays.asList(messages.get(0).getRole(),messages.get(1).getRole()));
        assertEquals(Arrays.asList("Set an alarm","I can prepare that."),Arrays.asList(messages.get(0).getText(),messages.get(1).getText()));
        assertEquals("set an alarm",messages.get(0).getSpeechTranscript());
        assertEquals("AVAILABLE",messages.get(0).getSpeechTranscriptStatus());
        assertEquals(1,db.history().conversations().size());
        assertEquals(1,db.history().toolOutcomes("conversation-1").size());
        HistoryToolOutcome saved=db.history().toolOutcomes("conversation-1").get(0);
        assertEquals(messages.get(1).getId(),saved.getMessageId());
        assertEquals("DECLINED",saved.getStatus());
        assertFalse(saved.getSucceeded());
    }

    @Test public void unavailableSpeechTranscriptIsPersistedSeparatelyFromAssistantText(){
        db=Room.inMemoryDatabaseBuilder(context,HistoryDatabase.class).build();
        HistoryRepository repository=new HistoryRepository(db);
        HistoryRepository.Turn turn=new HistoryRepository.Turn(
                "turn-asr-unavailable","conversation-asr","Voice","Summarize this recording","Audio answer",
                null,HistoryRepository.Status.COMPLETED,100,null,"UNAVAILABLE");

        assertTrue(repository.completeTurn(turn));
        List<HistoryMessage> messages=db.history().messages("conversation-asr");
        assertNull(messages.get(0).getSpeechTranscript());
        assertEquals("UNAVAILABLE",messages.get(0).getSpeechTranscriptStatus());
        assertEquals("Audio answer",messages.get(1).getText());
        assertNull(messages.get(1).getSpeechTranscriptStatus());
    }

    @Test public void cancelledAndFailedTurnsKeepTerminalStateAndRepeatedCommitDoesNotDuplicate(){
        db=Room.inMemoryDatabaseBuilder(context,HistoryDatabase.class).build();
        HistoryRepository repository=new HistoryRepository(db);
        HistoryRepository.Turn cancelled=new HistoryRepository.Turn(
                "turn-cancelled","conversation-1","Conversation","Question","partial answer",
                null,HistoryRepository.Status.CANCELLED,200,null);
        HistoryRepository.Turn failed=new HistoryRepository.Turn(
                "turn-failed","conversation-1","Conversation","Next question","",
                null,HistoryRepository.Status.FAILED,300,null);

        assertTrue(repository.completeTurn(cancelled));
        assertFalse(repository.completeTurn(cancelled));
        assertTrue(repository.completeTurn(failed));
        List<HistoryMessage> messages=db.history().messages("conversation-1");
        assertEquals(4,messages.size());
        assertEquals("CANCELLED",messages.get(1).getTurnStatus());
        assertEquals("FAILED",messages.get(3).getTurnStatus());
        assertEquals(1,db.history().conversations().size());
    }

    @Test public void toolOutcomeConflictRollsBackWholeTurnAndAllowsCleanRetry(){
        db=Room.inMemoryDatabaseBuilder(context,HistoryDatabase.class).build();
        HistoryRepository repository=new HistoryRepository(db);
        HistoryRepository.ToolExecution firstAction=new HistoryRepository.ToolExecution(
                "request-unique","set_timer","{\"seconds\":30}",false,"DECLINED","Declined",100);
        HistoryRepository.Turn first=new HistoryRepository.Turn("turn-first","conversation-1","Test",
                "First","First answer",null,HistoryRepository.Status.COMPLETED,100,firstAction);
        assertTrue(repository.completeTurn(first));

        HistoryRepository.ToolExecution duplicateAction=new HistoryRepository.ToolExecution(
                "request-unique","set_alarm","{\"hour\":7,\"minute\":30}",false,"DECLINED","Declined",200);
        HistoryRepository.Turn second=new HistoryRepository.Turn("turn-second","conversation-1","Test",
                "Second","Second answer",null,HistoryRepository.Status.COMPLETED,200,duplicateAction);
        assertThrows(android.database.sqlite.SQLiteConstraintException.class,()->repository.completeTurn(second));
        assertEquals("A failed outcome insert must not leave half a turn",2,db.history().messages("conversation-1").size());
        assertEquals("A failed transaction must roll back its conversation timestamp",100,
                db.history().conversations().get(0).getUpdatedAt());
        assertEquals(1,db.history().toolOutcomes("conversation-1").size());

        HistoryRepository.ToolExecution retryAction=new HistoryRepository.ToolExecution(
                "request-retry","set_alarm","{\"hour\":7,\"minute\":30}",false,"DECLINED","Declined",200);
        HistoryRepository.Turn retry=new HistoryRepository.Turn("turn-second","conversation-1","Test",
                "Second","Second answer",null,HistoryRepository.Status.COMPLETED,200,retryAction);
        assertTrue(repository.completeTurn(retry));
        assertEquals(4,db.history().messages("conversation-1").size());
        assertEquals(2,db.history().toolOutcomes("conversation-1").size());
    }

    @Test public void standaloneToolOutcomeIsRecordedOnceInItsConversation(){
        db=Room.inMemoryDatabaseBuilder(context,HistoryDatabase.class).build();
        HistoryRepository repository=new HistoryRepository(db);
        HistoryRepository.ToolExecution action=new HistoryRepository.ToolExecution(
                "proposal-1","set_timer","{\"seconds\":30}",true,"PERFORMED","Timer created",100);

        assertTrue(repository.appendToolOutcome("conversation-1","Actions",action));
        assertFalse(repository.appendToolOutcome("conversation-1","Actions",action));
        List<HistoryMessage> messages=db.history().messages("conversation-1");
        assertEquals(1,messages.size());
        assertEquals("tool",messages.get(0).getRole());
        assertEquals("Timer created",messages.get(0).getText());
        assertEquals(1,db.history().toolOutcomes("conversation-1").size());
    }

    @Test public void beginTurnPersistsUserBeforeCompletionAndSurvivesInterruptMarking(){
        db=Room.inMemoryDatabaseBuilder(context,HistoryDatabase.class).build();
        HistoryRepository repository=new HistoryRepository(db);
        HistoryRepository.TurnStart start=new HistoryRepository.TurnStart(
                "turn-live","conversation-live","Vision","What is in this photo?",100,"/files/history-media/photo.img");
        assertTrue(repository.beginTurn(start));
        List<HistoryMessage> midway=db.history().messages("conversation-live");
        assertEquals(2,midway.size());
        assertEquals("user",midway.get(0).getRole());
        assertEquals("/files/history-media/photo.img",midway.get(0).getMediaRef());
        assertEquals("GENERATING",midway.get(1).getTurnStatus());
        assertEquals("",midway.get(1).getText());

        assertEquals(1,repository.markInterruptedGenerations(150));
        List<HistoryMessage> interrupted=db.history().messages("conversation-live");
        assertEquals("INTERRUPTED",interrupted.get(1).getTurnStatus());
        assertEquals(HistoryRepository.INTERRUPTED_PLACEHOLDER,interrupted.get(1).getText());
        assertEquals("user",interrupted.get(0).getRole());

        HistoryRepository.Turn finished=new HistoryRepository.Turn(
                "turn-live","conversation-live","Vision","What is in this photo?","A cat on a sofa",
                null,HistoryRepository.Status.COMPLETED,200,null,null,"/files/history-media/photo.img");
        assertTrue(repository.completeTurn(finished));
        List<HistoryMessage> done=db.history().messages("conversation-live");
        assertEquals(2,done.size());
        assertEquals("COMPLETED",done.get(1).getTurnStatus());
        assertEquals("A cat on a sofa",done.get(1).getText());
    }

    @Test public void recoveryDoesNotInterruptTurnBegunAfterCutoff(){
        db=Room.inMemoryDatabaseBuilder(context,HistoryDatabase.class).build();
        HistoryRepository repository=new HistoryRepository(db);
        HistoryRepository.TurnStart start=new HistoryRepository.TurnStart(
                "turn-new","conversation-new","Chat","Hello",2000,"");
        assertTrue(repository.beginTurn(start));
        // Recovery cutoff is at/before begin time must not mark this live turn.
        assertEquals(0,repository.markInterruptedGenerations(2000));
        List<HistoryMessage> after=db.history().messages("conversation-new");
        assertEquals("GENERATING",after.get(1).getTurnStatus());
        HistoryRepository.Turn finished=new HistoryRepository.Turn(
                "turn-new","conversation-new","Chat","Hello","Hi there",
                null,HistoryRepository.Status.COMPLETED,2100,null,null,null);
        assertTrue(repository.completeTurn(finished));
        List<HistoryMessage> done=db.history().messages("conversation-new");
        assertEquals("COMPLETED",done.get(1).getTurnStatus());
        assertEquals("Hi there",done.get(1).getText());
    }

    @Test public void markInterruptedGenerationsOnlyTouchesAffectedConversations(){
        db=Room.inMemoryDatabaseBuilder(context,HistoryDatabase.class).build();
        HistoryRepository repository=new HistoryRepository(db);
        assertTrue(repository.beginTurn(new HistoryRepository.TurnStart(
                "turn-stale","conversation-stale","Stale","Interrupted question",100,null)));
        assertTrue(repository.completeTurn(new HistoryRepository.Turn(
                "turn-clean","conversation-clean","Clean","Completed question","Completed answer",
                null,HistoryRepository.Status.COMPLETED,200,null)));

        assertEquals(1,repository.markInterruptedGenerations(500));
        assertEquals("Affected conversation updatedAt advances to recovery cutoff",
                500L,db.history().conversation("conversation-stale").getUpdatedAt());
        assertEquals("Unaffected conversation updatedAt must not be scrambled",
                200L,db.history().conversation("conversation-clean").getUpdatedAt());
    }

    @Test public void blankCompletedToolProposalTurnCompletesInsteadOfStayingGenerating(){
        db=Room.inMemoryDatabaseBuilder(context,HistoryDatabase.class).build();
        HistoryRepository repository=new HistoryRepository(db);
        // Regression 2026-12-19: model emitted only a set_timer tool call, so
        // visible assistant text is blank while Approve/Reject is pending.
        // completeTurn used to throw on the blank-text invariant, leaving the
        // row GENERATING with raw tool markup and "history save failed".
        assertTrue(repository.beginTurn(new HistoryRepository.TurnStart(
                "turn-timer","conversation-timer","Set a timer","Set a timer for 5 minutes",100,null)));
        HistoryRepository.Turn finished=new HistoryRepository.Turn(
                "turn-timer","conversation-timer","Set a timer","Set a timer for 5 minutes","",
                null,HistoryRepository.Status.COMPLETED,200,null,null,null,null,
                java.util.Collections.emptyList(),true);
        assertTrue(repository.completeTurn(finished));
        List<HistoryMessage> done=db.history().messages("conversation-timer");
        assertEquals(2,done.size());
        assertEquals("COMPLETED",done.get(1).getTurnStatus());
        assertEquals("",done.get(1).getText());
        // The declined outcome then appends to the completed row.
        HistoryRepository.ToolExecution declined=new HistoryRepository.ToolExecution(
                "proposal-timer","set_timer","{\"seconds\":300}",false,"DECLINED",
                "Action was not executed",300);
        assertTrue(repository.appendToolOutcome("conversation-timer","Set a timer",declined));
        assertEquals(1,db.history().toolOutcomes("conversation-timer").size());
        // Blank completed text without tool calls is still rejected.
        assertThrows(IllegalArgumentException.class,()->new HistoryRepository.Turn(
                "turn-blank","conversation-timer","Set a timer","Question","",
                null,HistoryRepository.Status.COMPLETED,400,null));
    }

    @Test public void searchFindsIndexedTextAndSpeechTranscript() {
        db=Room.inMemoryDatabaseBuilder(context,HistoryDatabase.class).build();
        HistoryRepository repository=new HistoryRepository(db);
        db.history().insertConversation(new HistoryConversation("conversation","Chat",1,2));
        db.history().insertMessage(new HistoryMessage(
                "message-user","conversation",0,"user","Weather in Warsaw","spoken rain forecast",10));
        List<HistorySearchHit> textHits=repository.searchMessages("Warsaw");
        assertEquals(1,textHits.size());
        assertEquals("message-user",textHits.get(0).getMessageId());
        assertFalse(textHits.get(0).getSnippet().isBlank());
        assertFalse("FTS4 snippet must not leak -1 start marker", textHits.get(0).getSnippet().contains("-1"));
        assertTrue(textHits.get(0).getSnippet().contains(
                HistoryFtsQuery.SNIPPET_HIGHLIGHT_START + "Warsaw" + HistoryFtsQuery.SNIPPET_HIGHLIGHT_END));
        List<HistorySearchHit> speechHits=repository.searchMessages("rain");
        assertEquals(1,speechHits.size());
        assertEquals("message-user",speechHits.get(0).getMessageId());
        assertTrue("FTS4 col_idx=-1 must highlight speechTranscript", speechHits.get(0).getSnippet().contains(
                HistoryFtsQuery.SNIPPET_HIGHLIGHT_START + "rain" + HistoryFtsQuery.SNIPPET_HIGHLIGHT_END));
        assertTrue(repository.searchMessages("():\"*").isEmpty());
    }

    @Test public void hyphenatedCodeSearchHighlightsWithoutSentinelLeak() {
        db=Room.inMemoryDatabaseBuilder(context,HistoryDatabase.class).build();
        HistoryRepository repository=new HistoryRepository(db);
        db.history().insertConversation(new HistoryConversation("conv-code","Code",1,2));
        db.history().insertMessage(new HistoryMessage(
                "msg-code","conv-code",0,"assistant","Code BLUE-742 ready",null,10));
        List<HistorySearchHit> hits=repository.searchMessages("BLUE-742");
        assertEquals(1,hits.size());
        String snippet=hits.get(0).getSnippet();
        assertFalse("Snippet must not leak literal -1 sentinel: "+snippet,snippet.contains("-1"));
        assertEquals(
                "Code "+HistoryFtsQuery.SNIPPET_HIGHLIGHT_START+"BLUE"+HistoryFtsQuery.SNIPPET_HIGHLIGHT_END
                        +"-"+HistoryFtsQuery.SNIPPET_HIGHLIGHT_START+"742"+HistoryFtsQuery.SNIPPET_HIGHLIGHT_END
                        +" ready",
                snippet);
    }

    @Test public void searchMatchesUnicodeCaseAndDiacritics() {
        db=Room.inMemoryDatabaseBuilder(context,HistoryDatabase.class).build();
        HistoryRepository repository=new HistoryRepository(db);
        db.history().insertConversation(new HistoryConversation("conversation","Chat",1,2));
        db.history().insertMessage(new HistoryMessage(
                "pl-msg","conversation",0,"user","Zażółć gęślą jaźń",null,10));
        assertEquals(1,repository.searchMessages("zazolc").size());
        assertEquals(1,repository.searchMessages("ZAŻÓŁĆ").size());
        db.history().insertMessage(new HistoryMessage(
                "pl-msg-2","conversation",1,"user","Płyń przez Łódź",null,11));
        assertEquals(1,repository.searchMessages("lodz").size());
        assertEquals(1,repository.searchMessages("łódź").size());
    }

    @Test public void hyphenatedAndApostropheQueriesMatchStoredText() {
        db=Room.inMemoryDatabaseBuilder(context,HistoryDatabase.class).build();
        HistoryRepository repository=new HistoryRepository(db);
        db.history().insertConversation(new HistoryConversation("conversation","Punct",1,2));
        db.history().insertMessage(new HistoryMessage(
                "punct","conversation",0,"user","Send e-mail; I can't wait.",null,10));
        assertEquals(1,repository.searchMessages("e-mail").size());
        assertEquals(1,repository.searchMessages("can't").size());
    }

    @Test public void searchReflectsMessageUpdateAndDelete() {
        db=Room.inMemoryDatabaseBuilder(context,HistoryDatabase.class).build();
        HistoryRepository repository=new HistoryRepository(db);
        db.history().insertConversation(new HistoryConversation("conversation","Mutable",1,2));
        db.history().insertMessage(new HistoryMessage(
                "assistant-row","conversation",0,"assistant","before",null,10,"turn-1","COMPLETED"));
        assertEquals(1,repository.searchMessages("before").size());
        assertTrue(db.history().updateTurnText("turn-1","after",null)>0);
        assertTrue(repository.searchMessages("before").isEmpty());
        assertEquals(1,repository.searchMessages("after").size());
        assertEquals(1,db.history().deleteConversation("conversation"));
        assertTrue(repository.searchMessages("after").isEmpty());
    }

    @Test public void optimizeAfterDeleteAllLeavesSearchEmpty() {
        db=Room.inMemoryDatabaseBuilder(context,HistoryDatabase.class).build();
        HistoryRepository repository=new HistoryRepository(db);
        db.history().insertConversation(new HistoryConversation("conversation","All",1,2));
        db.history().insertMessage(new HistoryMessage("m","conversation",0,"user","retained token",null,10));
        assertEquals(1,repository.searchMessages("retained").size());
        assertEquals(1,db.history().deleteAllConversations());
        repository.optimizeMessagesFts();
        assertTrue(repository.searchMessages("retained").isEmpty());
    }

    @Test public void conversationSummaryPersistsWithoutDroppingMessages() {
        db=Room.inMemoryDatabaseBuilder(context,HistoryDatabase.class).build();
        HistoryRepository repository=new HistoryRepository(db);
        repository.beginTurn(new HistoryRepository.TurnStart("turn-1","conversation-1","Voice","First",100,null));
        repository.completeTurn(new HistoryRepository.Turn("turn-1","conversation-1","Voice","First","Answer 1",null,
                HistoryRepository.Status.COMPLETED,120,null,null,null));
        repository.beginTurn(new HistoryRepository.TurnStart("turn-2","conversation-1","Voice","Second",130,null));
        repository.completeTurn(new HistoryRepository.Turn("turn-2","conversation-1","Voice","Second","Answer 2",null,
                HistoryRepository.Status.COMPLETED,140,null,null,null));
        assertTrue(repository.updateConversationSummary("conversation-1","Voice","Older turns summarized",2L,150L));
        HistoryRepository.ConversationSummary summary=repository.conversationSummary("conversation-1");
        assertNotNull(summary);
        assertEquals("Older turns summarized",summary.getSummary());
        assertEquals(2L,summary.getSummarizedMessageCount());
        assertEquals("Full transcript must remain in Room",4,repository.messages("conversation-1").size());
    }

    @Test public void ledgerCreatedPerUserTurnWithPinClosureAndSummaryInteraction() {
        db=Room.inMemoryDatabaseBuilder(context,HistoryDatabase.class).build();
        HistoryRepository repository=new HistoryRepository(db);
        repository.beginTurn(new HistoryRepository.TurnStart("t1","c","Chat","apple pie recipe",100,null));
        repository.completeTurn(new HistoryRepository.Turn("t1","c","Chat","apple pie recipe","ok",null,
                HistoryRepository.Status.COMPLETED,110,null,null,null));
        repository.beginTurn(new HistoryRepository.TurnStart("t2","c","Chat","remember: never cinnamon",120,null));
        repository.completeTurn(new HistoryRepository.Turn("t2","c","Chat","remember: never cinnamon","ok",null,
                HistoryRepository.Status.COMPLETED,130,null,null,null));
        // Duplicate begin/complete must not duplicate the entry (unique sourceMessageId).
        assertFalse(repository.beginTurn(new HistoryRepository.TurnStart("t2","c","Chat","remember: never cinnamon",120,null)));
        List<RequestLedger.Entry> entries=repository.ledgerEntries("c");
        assertEquals(2,entries.size());
        assertEquals("OPEN",entries.get(0).getStatus());
        assertTrue(entries.get(1).getPinned());
        assertEquals("CONSTRAINT",entries.get(1).getKind());
        // Explicit user closing phrase closes the named entry; summary writes keep the ledger.
        repository.beginTurn(new HistoryRepository.TurnStart("t3","c","Chat","forget the apple pie",140,null));
        repository.completeTurn(new HistoryRepository.Turn("t3","c","Chat","forget the apple pie","ok",null,
                HistoryRepository.Status.COMPLETED,150,null,null,null));
        assertTrue(repository.updateConversationSummary("c","Chat","compacted",4L,160L));
        entries=repository.ledgerEntries("c");
        assertEquals(3,entries.size());
        assertEquals("DONE",entries.get(0).getStatus());
        assertEquals("OPEN",entries.get(1).getStatus());
        assertEquals(entries,repository.ledgerEntries("c"));
    }

    @Test public void ledgerVoiceEntryUsesFinalTranscriptAndPhotoNote() {
        db=Room.inMemoryDatabaseBuilder(context,HistoryDatabase.class).build();
        HistoryRepository repository=new HistoryRepository(db);
        repository.beginTurn(new HistoryRepository.TurnStart("t1","c","Chat",
                "Listen to this recording and answer.",100,"photo.jpg"));
        repository.completeTurn(new HistoryRepository.Turn("t1","c","Chat",
                "Listen to this recording and answer.","ok","brownie recipe",
                HistoryRepository.Status.COMPLETED,110,null,"AVAILABLE","photo.jpg"));
        List<RequestLedger.Entry> entries=repository.ledgerEntries("c");
        assertEquals(1,entries.size());
        assertEquals("brownie recipe [+1 photo]",entries.get(0).getText());
    }
}
