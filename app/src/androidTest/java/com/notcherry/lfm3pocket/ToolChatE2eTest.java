package com.notcherry.lfm3pocket;

import android.content.Context;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.List;
import java.util.UUID;
import static org.junit.Assert.*;

/** Exercises validated Android-action proposals through the real chat surface. */
@RunWith(AndroidJUnit4.class)
public final class ToolChatE2eTest {
    private TestLfm3PocketApplication app;
    private UiDevice device;
    private String pkg;
    private String historyConversationId;

    @Before public void prepare() {
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        app=(TestLfm3PocketApplication)context.getApplicationContext();
        app.resetTools();
        historyConversationId="tool-history-"+UUID.randomUUID();
        assertTrue(context.getSharedPreferences("MainActivity",Context.MODE_PRIVATE).edit()
                .putString("history_conversation_id",historyConversationId).commit());
        device=UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());
        pkg=context.getPackageName();
    }

    private ToolCoordinator.Outcome alarmProposal() {
        ToolRegistry.Parsed parsed=new ToolRegistry().parse(
                "{\"tool\":\"set_alarm\",\"arguments\":{\"hour\":7,\"minute\":30}}");
        assertTrue(parsed.isValid());
        return app.toolCoordinator().propose(parsed.request,ToolCoordinator.Source.MODEL_PROPOSAL);
    }

    private UiObject2 find(String id) {
        UiObject2 found=device.wait(Until.findObject(By.res(pkg,id)),12000);
        assertNotNull("Expected chat tool control "+id,found);
        return found;
    }

    // Approval/rejection resolves on a worker (card shows Executing/Declining
    // first), so wait for the terminal status text instead of reading the
    // transient one.
    private void awaitStatus(String text) {
        UiObject2 found=device.wait(
                Until.findObject(By.res(pkg,"tool_status").textContains(text)),12000);
        if (found == null) {
            UiObject2 status = device.findObject(By.res(pkg, "tool_status"));
            UiObject2 approve = device.findObject(By.res(pkg, "tool_approve"));
            org.junit.Assert.fail("Expected tool status containing: " + text
                    + " actual=[" + (status == null ? null : status.getText()) + "]"
                    + " approveBounds=" + (approve == null ? null : approve.getVisibleBounds())
                    + " display=" + device.getDisplayWidth() + "x" + device.getDisplayHeight()
                    + " toolCalls=" + app.toolCalls());
        }
    }

    // On the shorter CI emulator the taller timer/alarm card can put Approve
    // at the very bottom edge and a tap misses. Click the visible center and
    // re-click bounded only while the card is still pending.
    private void clickApprove() {
        for (int attempt = 0; attempt < 3; attempt++) {
            UiObject2 approve = find("tool_approve");
            if (approve.getVisibleBounds().bottom > device.getDisplayHeight() - 200) {
                int w = device.getDisplayWidth(), h = device.getDisplayHeight();
                device.swipe(w / 2, h * 3 / 4, w / 2, h / 3, 24);
                device.waitForIdle(500);
                approve = find("tool_approve");
            }
            android.graphics.Point center = approve.getVisibleCenter();
            device.click(center.x, center.y);
            UiObject2 resolved = device.wait(Until.findObject(
                    By.res(pkg, "tool_status").textContains("Executing")), 3000);
            if (resolved != null) return;
            if (device.findObject(By.res(pkg, "tool_approve")) == null) return;
        }
    }

    @Test public void approvedProposalShowsArgumentsAndOnlyReportsSuccessAfterHandlerReturns() {
        ToolRegistry.Parsed parsed=new ToolRegistry().parse(
                "{\"tool\":\"set_volume\",\"arguments\":{\"stream\":\"music\",\"percent\":40}}");
        assertTrue(parsed.isValid());
        ToolCoordinator.Outcome proposal=app.toolCoordinator().propose(
                parsed.request,ToolCoordinator.Source.MODEL_PROPOSAL);
        assertEquals("PENDING_CONFIRMATION",proposal.status);
        assertEquals(0,app.toolCalls());
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity->activity.presentToolOutcome(proposal));
            assertTrue(find("tool_details").getText().contains("Audio volume"));
            assertTrue(find("tool_details").getText().contains("percent: 40"));
            assertTrue(find("tool_risk").getText().contains("safe action"));
            awaitStatus("Needs your approval");
            clickApprove();
            awaitStatus("Action complete");
            assertTrue(find("tool_result").getText().contains("Test handler executed"));
            assertEquals(1,app.toolCalls());
            assertNull("Resolved actions must remove approval controls",device.wait(
                    Until.findObject(By.res(pkg,"tool_approve")),1000));
        }
        List<HistoryToolOutcome> saved=HistoryDatabase.get(
                InstrumentationRegistry.getInstrumentation().getTargetContext()).history().toolOutcomes(historyConversationId);
        assertEquals("Resolved chat action should be persisted once",1,saved.size());
        assertEquals("TEST_PERFORMED",saved.get(0).getStatus());
    }

    @Test public void rejectedProposalIsVisibleAndNeverCallsHandler() {
        ToolCoordinator.Outcome proposal=alarmProposal();
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity->activity.presentToolOutcome(proposal));
            assertTrue(find("tool_details").getText().contains("Set an alarm for 07:30?"));
            find("tool_reject").click();
            awaitStatus("Declined");
            assertTrue(find("tool_result").getText().contains("Action was not executed"));
            assertEquals(0,app.toolCalls());
            assertNull(device.wait(Until.findObject(By.res(pkg,"tool_approve")),1000));
        }
    }

    @Test public void handlerFailureIsVisibleInsteadOfAFalseSuccess() {
        app.failTool(true);
        ToolCoordinator.Outcome proposal=alarmProposal();
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity->activity.presentToolOutcome(proposal));
            awaitStatus("Needs your approval");
            clickApprove();
            awaitStatus("Action failed");
            assertTrue(find("tool_result").getText().contains("Test handler failed"));
            assertEquals(1,app.toolCalls());
            assertNull(device.wait(Until.findObject(By.res(pkg,"tool_approve")),1000));
        }
    }

    @Test public void completedSafeActionShowsItsArgumentsAndResultWithoutConsentControls() {
        ToolRegistry.Parsed parsed=new ToolRegistry().parse(
                "{\"tool\":\"set_volume\",\"arguments\":{\"stream\":\"music\",\"percent\":35}}");
        assertTrue(parsed.isValid());
        ToolCoordinator.Outcome outcome=app.toolCoordinator().propose(
                parsed.request,ToolCoordinator.Source.USER_ACTION);
        assertEquals("TEST_PERFORMED",outcome.status);
        assertEquals("Handler must finish before its result is displayed",1,app.toolCalls());
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity->activity.presentToolOutcome(parsed.request,outcome));
            assertTrue(find("tool_details").getText().contains("Audio volume"));
            assertTrue(find("tool_details").getText().contains("stream: \"music\""));
            assertTrue(find("tool_details").getText().contains("percent: 35"));
            assertTrue(find("tool_risk").getText().contains("safe action"));
            awaitStatus("Action complete");
            assertTrue(find("tool_result").getText().contains("Test handler executed"));
            assertNull(device.wait(Until.findObject(By.res(pkg,"tool_approve")),1000));
            assertEquals(1,app.toolCalls());
        }
    }

    @Test public void timerProposalRequiresChatApprovalAndShowsOpenedRequestWithoutClaimingCreation() {
        ToolRegistry.Parsed parsed=new ToolRegistry().parse(
                "{\"tool\":\"set_timer\",\"arguments\":{\"seconds\":75,\"label\":\"Tea break\"}}");
        assertTrue(parsed.isValid());
        ToolCoordinator.Outcome proposal=app.toolCoordinator().propose(
                parsed.request,ToolCoordinator.Source.MODEL_PROPOSAL);
        assertEquals("PENDING_CONFIRMATION",proposal.status);
        assertEquals(0,app.toolCalls());

        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity->activity.presentToolOutcome(proposal));
            assertTrue(find("tool_details").getText().contains("Set a timer for 1 minute 15 seconds?"));
            assertFalse(find("tool_details").getText().contains("seconds:"));
            assertTrue(device.wait(Until.findObject(By.textContains("Tea break")), 5000) != null);
            awaitStatus("expires in 60 seconds");
            awaitStatus("Needs your approval");
            clickApprove();
            awaitStatus("Action complete");
            assertTrue(find("tool_result").getText().contains("Timer request sent"));
            assertTrue(find("tool_result").getText().contains("verify it started"));
            assertFalse(find("tool_result").getText().toLowerCase().contains("timer created"));
            assertEquals("A single approval invokes exactly one validated timer request",1,app.toolCalls());
            assertTrue(app.lastToolRequest() instanceof ToolRegistry.TimerRequest);
            ToolRegistry.TimerRequest request=(ToolRegistry.TimerRequest)app.lastToolRequest();
            assertEquals(75,request.seconds);
            assertEquals("Tea break",request.label);
            assertNull(device.wait(Until.findObject(By.res(pkg,"tool_approve")),1000));
        }
    }

    @Test public void persistentAlarmProposalNeedsAppConfirmationAndShowsExactClockRequest() {
        ToolRegistry.Parsed parsed=new ToolRegistry().parse(
                "{\"tool\":\"set_alarm\",\"arguments\":{\"hour\":8,\"minute\":15,\"label\":\"Standup\"}}");
        assertTrue(parsed.isValid());
        ToolCoordinator.Outcome proposal=app.toolCoordinator().propose(
                parsed.request,ToolCoordinator.Source.MODEL_PROPOSAL);
        assertEquals("PENDING_CONFIRMATION",proposal.status);
        assertEquals(0,app.toolCalls());

        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity->activity.presentToolOutcome(proposal));
            assertTrue(find("tool_details").getText().contains("Set an alarm for 08:15?"));
            assertFalse(find("tool_details").getText().contains("hour:"));
            assertTrue(device.wait(Until.findObject(By.textContains("Standup")), 5000) != null);
            assertTrue(find("tool_risk").getText().contains("confirmation"));
            awaitStatus("Needs your approval");
            clickApprove();
            awaitStatus("Action complete");
            assertTrue(find("tool_result").getText().contains("Alarm request sent"));
            assertTrue(find("tool_result").getText().contains("08:15"));
            assertTrue(find("tool_result").getText().contains("Check Clock"));
            assertFalse(find("tool_result").getText().toLowerCase().contains("alarm created"));
            assertEquals("Approval invokes exactly one validated alarm request",1,app.toolCalls());
            assertTrue(app.lastToolRequest() instanceof ToolRegistry.AlarmRequest);
            ToolRegistry.AlarmRequest request=(ToolRegistry.AlarmRequest)app.lastToolRequest();
            assertEquals(8,request.hour);
            assertEquals(15,request.minute);
            assertEquals("Standup",request.label);
            assertNull(device.wait(Until.findObject(By.res(pkg,"tool_approve")),1000));
        }
        List<HistoryToolOutcome> saved=HistoryDatabase.get(
                InstrumentationRegistry.getInstrumentation().getTargetContext()).history().toolOutcomes(historyConversationId);
        assertEquals(1,saved.size());
        assertEquals("set_alarm",saved.get(0).getTool());
        assertEquals("TEST_ALARM_REQUEST_OPENED",saved.get(0).getStatus());
    }

    @Test public void modelInstalledAppProposalNeedsChatApprovalAndNamesTheExactPackage() {
        ToolRegistry.Parsed parsed=new ToolRegistry().parse(
                "{\"tool\":\"open_application\",\"arguments\":{\"package\":\"com.example.notes\"}}");
        assertTrue(parsed.isValid());
        ToolCoordinator.Outcome proposal=app.toolCoordinator().propose(
                parsed.request,ToolCoordinator.Source.MODEL_PROPOSAL);
        assertEquals("PENDING_CONFIRMATION",proposal.status);
        assertEquals(0,app.toolCalls());

        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity->activity.presentToolOutcome(proposal));
            assertTrue(find("tool_details").getText().contains("Open app"));
            assertTrue(find("tool_details").getText().contains("com.example.notes"));
            awaitStatus("Needs your approval");
            clickApprove();
            awaitStatus("Action complete");
            assertTrue(find("tool_result").getText().contains("Test handler executed"));
            assertEquals(1,app.toolCalls());
            assertTrue(app.lastToolRequest() instanceof ToolRegistry.ApplicationRequest);
            assertEquals("com.example.notes",((ToolRegistry.ApplicationRequest)app.lastToolRequest()).packageName);
            assertNull(device.wait(Until.findObject(By.res(pkg,"tool_approve")),1000));
        }
    }

    @Test public void rejectedInstalledAppProposalDoesNotCallTheLauncherHandler() {
        ToolRegistry.Parsed parsed=new ToolRegistry().parse(
                "{\"tool\":\"open_application\",\"arguments\":{\"package\":\"com.example.notes\"}}");
        assertTrue(parsed.isValid());
        ToolCoordinator.Outcome proposal=app.toolCoordinator().propose(
                parsed.request,ToolCoordinator.Source.MODEL_PROPOSAL);
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity->activity.presentToolOutcome(proposal));
            assertTrue(find("tool_details").getText().contains("com.example.notes"));
            find("tool_reject").click();
            awaitStatus("Declined");
            assertTrue(find("tool_result").getText().contains("Action was not executed"));
            assertEquals(0,app.toolCalls());
        }
    }

    @Test public void modelSettingsProposalShowsPageAndOpensOnlyAfterApproval() {
        ToolRegistry.Parsed parsed=new ToolRegistry().parse(
                "{\"tool\":\"open_settings\",\"arguments\":{\"page\":\"wifi\"}}");
        assertTrue(parsed.isValid());
        ToolCoordinator.Outcome proposal=app.toolCoordinator().propose(
                parsed.request,ToolCoordinator.Source.MODEL_PROPOSAL);
        assertEquals("PENDING_CONFIRMATION",proposal.status);
        assertEquals(0,app.toolCalls());

        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity->activity.presentToolOutcome(proposal));
            assertTrue(find("tool_details").getText().contains("Open settings"));
            assertTrue(find("tool_details").getText().contains("page: \"wifi\""));
            awaitStatus("Needs your approval");
            clickApprove();
            awaitStatus("Action complete");
            assertTrue(find("tool_result").getText().contains("Test handler executed"));
            assertEquals(1,app.toolCalls());
            assertTrue(app.lastToolRequest() instanceof ToolRegistry.SettingsRequest);
            assertEquals("wifi",((ToolRegistry.SettingsRequest)app.lastToolRequest()).page);
        }
    }

    @Test public void copyProposalRequiresApprovalAndShowsExactRequestedText() {
        String exact="copy this exact text";
        ToolRegistry.Parsed parsed=new ToolRegistry().parse(
                "{\"tool\":\"copy_text\",\"arguments\":{\"text\":\""+exact+"\"}}");
        assertTrue(parsed.isValid());
        ToolCoordinator.Outcome proposal=app.toolCoordinator().propose(
                parsed.request,ToolCoordinator.Source.MODEL_PROPOSAL);
        assertEquals("PENDING_CONFIRMATION",proposal.status);
        assertEquals(0,app.toolCalls());

        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity->activity.presentToolOutcome(proposal));
            assertTrue(find("tool_details").getText().contains("Copy text"));
            assertTrue(find("tool_details").getText().contains(exact));
            clickApprove();
            awaitStatus("Action complete");
            assertEquals(1,app.toolCalls());
            assertEquals(exact,((ToolRegistry.TextRequest)app.lastToolRequest()).text);
        }
    }

    @Test public void shareProposalRequiresApprovalAndReportsChooserNotDelivery() {
        String exact="share only after choosing a destination";
        ToolRegistry.Parsed parsed=new ToolRegistry().parse(
                "{\"tool\":\"share_text\",\"arguments\":{\"text\":\""+exact+"\"}}");
        assertTrue(parsed.isValid());
        ToolCoordinator.Outcome proposal=app.toolCoordinator().propose(
                parsed.request,ToolCoordinator.Source.MODEL_PROPOSAL);
        assertEquals("PENDING_CONFIRMATION",proposal.status);
        assertEquals(0,app.toolCalls());

        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity->activity.presentToolOutcome(proposal));
            assertTrue(find("tool_details").getText().contains("Share text"));
            assertTrue(find("tool_details").getText().contains(exact));
            clickApprove();
            awaitStatus("Action complete");
            assertEquals(1,app.toolCalls());
            assertEquals(exact,((ToolRegistry.TextRequest)app.lastToolRequest()).text);
        }
    }

    @Test public void flashlightProposalUsesChatApprovalAndShowsTheValidatedResult() {
        ToolRegistry.Parsed parsed=new ToolRegistry().parse(
                "{\"tool\":\"toggle_flashlight\",\"arguments\":{\"on\":true}}");
        assertTrue(parsed.isValid());
        ToolCoordinator.Outcome proposal=app.toolCoordinator().propose(
                parsed.request,ToolCoordinator.Source.MODEL_PROPOSAL);
        assertEquals("PENDING_CONFIRMATION",proposal.status);
        assertEquals(0,app.toolCalls());

        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity->activity.presentToolOutcome(proposal));
            assertTrue(find("tool_details").getText().contains("Flashlight"));
            assertTrue(find("tool_details").getText().contains("on: true"));
            assertTrue(find("tool_risk").getText().contains("safe action"));
            awaitStatus("Needs your approval");
            clickApprove();
            awaitStatus("Action complete");
            assertTrue(find("tool_result").getText().contains("Test handler executed"));
            assertEquals("Approval should invoke the installed fake handler exactly once",1,app.toolCalls());
            assertNull(device.wait(Until.findObject(By.res(pkg,"tool_approve")),1000));
        }
        List<HistoryToolOutcome> saved=HistoryDatabase.get(
                InstrumentationRegistry.getInstrumentation().getTargetContext()).history().toolOutcomes(historyConversationId);
        assertEquals(1,saved.size());
        assertEquals("toggle_flashlight",saved.get(0).getTool());
        assertEquals("TEST_PERFORMED",saved.get(0).getStatus());
    }

    @Test public void safeMusicVolumeProposalShowsExactStreamAndPercentThroughChatApproval() {
        ToolRegistry.Parsed parsed=new ToolRegistry().parse(
                "{\"tool\":\"set_volume\",\"arguments\":{\"stream\":\"music\",\"percent\":35}}");
        assertTrue(parsed.isValid());
        ToolCoordinator.Outcome proposal=app.toolCoordinator().propose(
                parsed.request,ToolCoordinator.Source.MODEL_PROPOSAL);
        assertEquals("PENDING_CONFIRMATION",proposal.status);
        assertEquals(0,app.toolCalls());

        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity->activity.presentToolOutcome(proposal));
            assertTrue(find("tool_details").getText().contains("Audio volume"));
            assertTrue(find("tool_details").getText().contains("stream: \"music\""));
            assertTrue(find("tool_details").getText().contains("percent: 35"));
            assertTrue(find("tool_risk").getText().contains("safe action"));
            awaitStatus("Needs your approval");
            clickApprove();
            awaitStatus("Action complete");
            assertTrue(find("tool_result").getText().contains("Test handler executed"));
            assertEquals(1,app.toolCalls());
            assertNull(device.wait(Until.findObject(By.res(pkg,"tool_approve")),1000));
        }
        List<HistoryToolOutcome> saved=HistoryDatabase.get(
                InstrumentationRegistry.getInstrumentation().getTargetContext()).history().toolOutcomes(historyConversationId);
        assertEquals(1,saved.size());
        assertEquals("set_volume",saved.get(0).getTool());
        assertEquals("TEST_PERFORMED",saved.get(0).getStatus());
    }
}
