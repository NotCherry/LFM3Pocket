package com.notcherry.lfm3pocket;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.pm.PackageManager;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.work.WorkerParameters;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Constructor;
import java.util.List;

/**
 * Exercises the REAL production {@link Lfm3PocketApplication} dependency graph on Android
 * without {@link TestLfm3PocketApplication} fake overrides, closing the fake-application blindspot.
 */
@RunWith(AndroidJUnit4.class)
public final class ProductionWiringContractTest {

    /**
     * Production {@link Lfm3PocketApplication} attached to the real target Context with zero
     * overridden factory methods.
     */
    private static final class RealWiredApplication extends Lfm3PocketApplication {
        RealWiredApplication(Context base) {
            attachBaseContext(base);
        }
    }

    private static RealWiredApplication newRealApp() {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        return new RealWiredApplication(target);
    }

    @Test
    public void productionGraphWiresRealEnginesProvidersAndFactories() {
        RealWiredApplication realApp = newRealApp();

        InferenceEngine engine = realApp.inferenceEngine();
        assertNotNull("Production InferenceEngine must instantiate", engine);
        assertEquals(NativeInferenceEngine.class, engine.getClass());

        AndroidActionExecutor executor = realApp.actionExecutor();
        assertNotNull("Production AndroidActionExecutor must instantiate", executor);
        assertEquals(AndroidToolsExecutor.class, executor.getClass());

        List<ExternalToolProvider> providers = realApp.externalToolProviders();
        assertEquals(2, providers.size());
        assertTrue(providers.get(0) instanceof CustomShortcutStore);
        assertTrue(providers.get(1) instanceof McpToolProvider);

        assertNotNull(realApp.externalModels());
        assertNotNull(realApp.messageDraftStore());
        assertNotNull(realApp.newPlaybackTrackFactory());
        assertNotNull(realApp.createCalendarGateway());
    }

    @Test
    public void productionToolCoordinatorExecutesSafeBuiltinsEndToEnd() {
        RealWiredApplication realApp = newRealApp();
        ToolRegistry registry = new ToolRegistry();
        ToolCoordinator coordinator = realApp.toolCoordinator();

        ToolRegistry.Parsed calc = registry.parse(
                "{\"tool\":\"calculator\",\"arguments\":{\"expression\":\"(14 + 6) * 3\"}}");
        assertTrue(calc.status, calc.isValid());
        ToolCoordinator.Outcome calcOutcome =
                coordinator.propose(calc.request, ToolCoordinator.Source.USER_ACTION);
        assertEquals("CALCULATOR_RESULT", calcOutcome.status);
        assertNotNull(calcOutcome.result);
        assertTrue(calcOutcome.result.succeeded);
        assertTrue("Expected 60 in result: " + calcOutcome.result.message,
                calcOutcome.result.message.contains("60"));

        ToolRegistry.Parsed unit = registry.parse(
                "{\"tool\":\"unit_convert\",\"arguments\":{\"value\":100,\"from\":\"c\",\"to\":\"f\"}}");
        assertTrue(unit.status, unit.isValid());
        ToolCoordinator.Outcome unitProposal =
                coordinator.propose(unit.request, ToolCoordinator.Source.MODEL_PROPOSAL);
        assertEquals("PENDING_CONFIRMATION", unitProposal.status);
        ToolCoordinator.Outcome unitApproved = coordinator.approve(unitProposal.proposal.id);
        assertEquals("UNIT_CONVERT_RESULT", unitApproved.status);
        assertNotNull(unitApproved.result);
        assertTrue(unitApproved.result.succeeded);
        assertTrue("Expected 212 in result: " + unitApproved.result.message,
                unitApproved.result.message.contains("212"));

        ToolRegistry.Parsed now = registry.parse(
                "{\"tool\":\"current_time\",\"arguments\":{}}");
        assertTrue(now.status, now.isValid());
        ToolCoordinator.Outcome nowOutcome =
                coordinator.propose(now.request, ToolCoordinator.Source.USER_ACTION);
        assertNotNull(nowOutcome.result);
        assertTrue(nowOutcome.result.succeeded);
        assertFalse(nowOutcome.result.message.trim().isEmpty());
    }

    @Test
    public void productionPermissionPolicyEnforcesDefaultDenyWithActionableMessages() {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        RuntimePreferences prefs = new RuntimePreferences(target);
        prefs.raw().edit()
                .remove("search_enabled")
                .remove("search_base_url")
                .remove("workspace_tree_uri")
                .remove("calendar_write_id")
                .commit();

        RealWiredApplication realApp = newRealApp();
        ToolRegistry registry = new ToolRegistry();
        ToolCoordinator coordinator = realApp.toolCoordinator();

        String[] policyGatedPayloads = {
                "{\"tool\":\"web_search\",\"arguments\":{\"query\":\"hanami\"}}",
                "{\"tool\":\"fs_list\",\"arguments\":{}}",
                "{\"tool\":\"create_event\",\"arguments\":{\"title\":\"Check\",\"start_iso\":\"2026-12-01T10:00:00Z\",\"end_iso\":\"2026-12-01T11:00:00Z\"}}",
        };
        for (String payload : policyGatedPayloads) {
            ToolRegistry.Parsed parsed = registry.parse(payload);
            assertTrue(payload + " => " + parsed.status, parsed.isValid());
            ToolCoordinator.Outcome outcome =
                    coordinator.propose(parsed.request, ToolCoordinator.Source.MODEL_PROPOSAL);
            assertEquals("Expected PERMISSION_DENIED for " + payload, "PERMISSION_DENIED", outcome.status);
            assertNotNull(outcome.result);
            assertFalse(outcome.result.succeeded);
            assertFalse("Expected non-blank denial message for " + payload,
                    outcome.result.message == null || outcome.result.message.trim().isEmpty());
        }

        if (target.checkSelfPermission(android.Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            ToolRegistry.Parsed flash = registry.parse(
                    "{\"tool\":\"toggle_flashlight\",\"arguments\":{\"on\":true}}");
            assertTrue(flash.status, flash.isValid());
            ToolCoordinator.Outcome denied =
                    coordinator.propose(flash.request, ToolCoordinator.Source.MODEL_PROPOSAL);
            assertEquals("PERMISSION_DENIED", denied.status);
            assertTrue(denied.result.message.contains("Camera"));
        }
    }

    @Test
    public void reflectionTargetsRoomAndWorkersAreResolvableAtRuntime() throws Exception {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        HistoryDatabase db = HistoryDatabase.get(target);
        assertNotNull(db);
        assertEquals("com.notcherry.lfm3pocket.HistoryDatabase_Impl", db.getClass().getName());
        assertNotNull(db.history());

        for (String workerName : new String[]{
                "com.notcherry.lfm3pocket.ReminderWorker",
                "com.notcherry.lfm3pocket.ModelDownloadWorker",
        }) {
            Class<?> workerClass = Class.forName(workerName);
            Constructor<?> ctor = workerClass.getConstructor(Context.class, WorkerParameters.class);
            assertNotNull("Missing WorkManager reflection constructor on " + workerName, ctor);
        }
    }
}
