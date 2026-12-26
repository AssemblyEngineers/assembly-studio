package org.assemblyengine.studio.workspace.drawing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.event.KeyEvent;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.serve.Retained;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.ToolSession;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.workspace.ReviewScreenshotTest;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.junit.jupiter.api.Test;

class ToolDiscoveryTest {
  @Test
  void aPreviouslyAvailablePaletteInvocationCannotStartDuringANewCheck() throws Exception {
    try (var fixture = new Fixture()) {
      fixture.channel.nextCatalog().succeed("original");
      fixture.assertReady("original");
      edt(() -> {
        String id = fixture.startAction();
        var invoke = fixture.actions.availableInvocation(id).orElseThrow();
        fixture.language.check++;
        invoke.run();
        assertTrue(fixture.channel.starts.isEmpty());
        assertNotNull(fixture.actions.unavailableReason(id));
      });
    }
  }

  @Test
  void aCheckWithTheSameSnapshotAndVersionsStillRefreshesAvailableTools() throws Exception {
    try (var fixture = new Fixture()) {
      fixture.channel.nextCatalog().succeed("original");
      fixture.assertReady("original");
      fixture.change(() -> fixture.language.check++);
      fixture.assertDiscovering();
      fixture.channel.nextCatalog().succeed("replacement");
      fixture.assertReady("replacement");
    }
  }

  @Test
  void anOpenCreateElementDialogCannotUseAToolRemovedByTheNextCheck() throws Exception {
    try (var fixture = new Fixture()) {
      fixture.channel.nextCatalog().succeed("original");
      fixture.assertReady("original");
      var dialog = new AtomicReference<DialogScaffold>();
      edt(() -> fixture.openScratchDialog(dialog));
      fixture.change(() -> fixture.language.snapshot = Optional.of("new-compile"));
      fixture.channel.nextCatalog().succeed("replacement");
      fixture.assertReady("replacement");
      edt(() -> {
        BlockedButtons.assertInert(dialog.get().primaryButton());
        dialog.get().primaryButton().doClick(0);
        assertTrue(fixture.channel.starts.isEmpty());
      });
      ReviewScreenshotTest.shootEveryTheme(
          "drawing-tool-changed", dialog.get(), new Dimension(440, 420));
    }
  }

  @Test
  void aFailedSourceCheckCannotMakeTheRetainedCatalogActionable() throws Exception {
    try (var fixture = new Fixture()) {
      fixture.channel.nextCatalog().succeed("original");
      fixture.assertReady("original");
      fixture.change(() -> {
        fixture.language.check++;
        fixture.language.completedCheck = Optional.of(new LanguageServer.DesignCheck(2, false));
      });
      fixture.assertWaiting();
      assertEquals(
          "Open Findings to see what is preventing the design from loading.",
          fixture.observe().scratch());
      assertEquals(1, fixture.channel.requests.get());
      fixture.change(() ->
          fixture.language.completedCheck = Optional.of(new LanguageServer.DesignCheck(3, true)));
      fixture.channel.nextCatalog().succeed("original");
      fixture.assertReady("original");
    }
  }

  @Test
  void anOpenCreateElementDialogCannotUseAnIdenticalToolFromAnotherConnection() throws Exception {
    try (var fixture = new Fixture()) {
      fixture.channel.nextCatalog().succeed("original");
      fixture.assertReady("original");
      var dialog = new AtomicReference<DialogScaffold>();
      edt(() -> fixture.openScratchDialog(dialog));
      fixture.change(() -> fixture.language.generation++);
      fixture.channel.nextCatalog().succeed("original");
      fixture.assertReady("original");
      edt(() -> {
        dialog.get().primaryButton().doClick(0);
        assertTrue(fixture.channel.starts.isEmpty());
      });
    }
  }

  @Test
  void aCreateElementDialogKeepsItsInputsWhenTheSameToolBecomesReadyAgain() throws Exception {
    try (var fixture = new Fixture()) {
      fixture.channel.nextCatalog().succeed("original");
      fixture.assertReady("original");
      var dialog = new AtomicReference<DialogScaffold>();
      edt(() -> fixture.openScratchDialog(dialog));
      fixture.change(() -> fixture.language.check++);
      edt(() -> BlockedButtons.assertInert(dialog.get().primaryButton()));
      fixture.channel.nextCatalog().succeed("original");
      edt(() -> {
        assertTrue(Buttons.acts(dialog.get().primaryButton()));
        dialog.get().primaryButton().doClick(0);
        assertEquals(1, fixture.channel.starts.size());
        assertEquals("original", fixture.channel.starts.getFirst().get("tool"));
        assertEquals("new_piece", fixture.channel.starts.getFirst().get("name"));
      });
    }
  }

  @Test
  void openingADesignFileWaitsForItsCheckAndStartsOnlyTheRequestedTool() throws Exception {
    try (var fixture = new Fixture()) {
      fixture.channel.nextCatalog().succeed("original");
      fixture.assertReady("original");
      var opened = new AtomicReference<Runnable>();
      edt(() -> fixture.requestDrawingInClosedFile(opened));
      fixture.change(() -> {
        fixture.language.files = Map.of("piece.ae", 1, "other.ae", 1);
        fixture.language.stale = true;
        fixture.closedFile = null;
        opened.get().run();
        assertTrue(fixture.channel.starts.isEmpty());
      });
      fixture.change(() -> {
        fixture.language.bound = fixture.language.files;
        fixture.language.snapshot = Optional.of("opened-file-snapshot");
        fixture.language.stale = false;
      });
      fixture.channel.nextCatalog().succeed("original");
      edt(() -> {
        assertEquals(1, fixture.channel.starts.size());
        assertEquals("original", fixture.channel.starts.getFirst().get("tool"));
        assertEquals("other.ae", fixture.channel.starts.getFirst().get("path"));
        assertEquals("opened-file-snapshot", fixture.channel.starts.getFirst().get("snapshot"));
      });
    }
  }

  @Test
  void theWaitForCheckStatusClearsWhenTheToolsLoadAndTheDrawingStarts() throws Exception {
    waitForCheckStatusAfterStart(null, null);
  }

  @Test
  void aStatusPostedElsewhereWhileWaitingOutlivesTheDrawingStart() throws Exception {
    waitForCheckStatusAfterStart("Copied piece.ae.", "Copied piece.ae.");
  }

  private static void waitForCheckStatusAfterStart(String later, String expected) throws Exception {
    try (var fixture = new Fixture()) {
      fixture.channel.nextCatalog().succeed("original");
      fixture.assertReady("original");
      var opened = new AtomicReference<Runnable>();
      edt(() -> fixture.requestDrawingInClosedFile(opened));
      fixture.change(() -> {
        fixture.language.files = Map.of("piece.ae", 1, "other.ae", 1);
        fixture.language.stale = true;
        fixture.closedFile = null;
        opened.get().run();
        assertEquals("Drawing tools will load after the design check finishes.", fixture.status);
        if (later != null) fixture.status = later;
      });
      fixture.change(() -> {
        fixture.language.bound = fixture.language.files;
        fixture.language.snapshot = Optional.of("opened-file-snapshot");
        fixture.language.stale = false;
      });
      fixture.channel.nextCatalog().succeed("original");
      edt(() -> {
        assertEquals(1, fixture.channel.starts.size());
        assertEquals(expected, fixture.status);
      });
    }
  }

  @Test
  void anEarlierFileOpenCannotStartAfterTheCatalogChanges() throws Exception {
    try (var fixture = new Fixture()) {
      fixture.channel.nextCatalog().succeed("original");
      fixture.assertReady("original");
      var opened = new AtomicReference<Runnable>();
      edt(() -> fixture.requestDrawingInClosedFile(opened));
      fixture.change(() -> fixture.language.snapshot = Optional.of("new-compile"));
      fixture.channel.nextCatalog().succeed("replacement");
      edt(() -> {
        fixture.closedFile = null;
        opened.get().run();
        assertTrue(fixture.channel.starts.isEmpty());
      });
    }
  }

  @Test
  void aNewDrawingChoiceSupersedesAnEarlierFileOpen() throws Exception {
    try (var fixture = new Fixture()) {
      fixture.channel.nextCatalog().succeed("original");
      fixture.assertReady("original");
      var opened = new AtomicReference<Runnable>();
      var dialog = new AtomicReference<DialogScaffold>();
      edt(() -> {
        fixture.requestDrawingInClosedFile(opened);
        fixture.openScratchDialog(dialog);
        fixture.closedFile = null;
        opened.get().run();
        assertTrue(fixture.channel.starts.isEmpty());
        dialog.get().primaryButton().doClick(0);
        assertEquals(1, fixture.channel.starts.size());
        assertEquals("piece.ae", fixture.channel.starts.getFirst().get("path"));
      });
    }
  }

  @Test
  void aReplacementDuringTheEditorReadCannotReceiveTheStartOrItsRetry() throws Exception {
    try (var fixture = new Fixture()) {
      fixture.channel.nextCatalog().succeed("original");
      fixture.assertReady("original");
      edt(() -> {
        fixture.readBuffer = () -> fixture.channel.generation++;
        MenuBars.dispatch(fixture.context, fixture.startAction());
        assertTrue(fixture.channel.starts.isEmpty());
        assertEquals(
            "The drawing tools changed. Choose a tool again.",
            fixture.actions.unavailableReason("tools.retry-drawing"));
        MenuBars.dispatch(fixture.context, "tools.retry-drawing");
        assertTrue(fixture.channel.starts.isEmpty());
      });
    }
  }

  @Test
  void activeModuleDrawingCanStillCancelWhileDiscoveryWaitsForAJob() throws Exception {
    try (var fixture = new Fixture()) {
      fixture.channel.nextCatalog().succeed("original");
      fixture.assertReady("original");
      var tool = new AtomicReference<Viewport.ToolRegistration>();
      edt(() -> {
        tool.set(fixture.register("original"));
        tool.get().requestActivation();
        assertEquals("1", fixture.panel.session().session());
      });
      fixture.change(() -> fixture.language.check++);
      var listing = fixture.channel.nextCatalog();
      edt(() -> {
        assertTrue(fixture.panel.loading());
        assertTrue(tool.get().unavailableReason().isEmpty());
        listing.refuse(new ServeRefusal(-32803, "Job running", Map.of("job", "2")));
      });
      edt(() -> {
        assertTrue(fixture.panel.loading());
        tool.get().requestActivation();
        assertNull(fixture.panel.session().session());
        assertEquals(1, fixture.channel.cancellations);
      });
    }
  }

  @Test
  void aModuleSwitchCannotBeginAToolRemovedWhileCancellationWasInFlight() throws Exception {
    try (var fixture = new Fixture()) {
      fixture.channel.nextCatalog().succeed("original", "replacement");
      edt(() -> {
        fixture.register("original").requestActivation();
        fixture.channel.cancelling = new CompletableFuture<>();
        fixture.register("replacement").requestActivation();
        assertEquals(1, fixture.channel.cancellations);
      });
      fixture.change(() -> fixture.language.check++);
      fixture.channel.nextCatalog().succeed("original");
      edt(() -> {
        fixture.channel.cancelling.complete(null);
        assertEquals(1, fixture.channel.starts.size());
        assertEquals("original", fixture.channel.starts.getFirst().get("tool"));
        assertNull(fixture.panel.session().session());
      });
    }
  }

  @Test
  void aModuleSwitchKeepsTheRequestedDesignFileAfterATabSwitchAndEdit() throws Exception {
    try (var fixture = new Fixture()) {
      fixture.channel.nextCatalog().succeed("original", "replacement");
      var activeFile = new AtomicReference<>("first.ae");
      edt(() -> {
        fixture.panel.select(null);
        fixture.panel.activeFile(activeFile::get);
        fixture.register("original").requestActivation();
        assertEquals("first.ae", fixture.channel.starts.getFirst().get("path"));
        fixture.channel.cancelling = new CompletableFuture<>();
        fixture.register("replacement").requestActivation();
        assertEquals(1, fixture.channel.cancellations);
        assertEquals(1, fixture.channel.starts.size());
        activeFile.set("second.ae");
        fixture.buffers.put("first.ae", "# test_piece_1 is reserved");
      });
      fixture.change(
          () -> {
            fixture.language.files = Map.of("first.ae", 2, "second.ae", 1);
            fixture.language.bound = fixture.language.files;
            fixture.language.snapshot = Optional.of("edited-file-snapshot");
          },
          false);
      fixture.channel.nextCatalog().succeed("original", "replacement");
      edt(() -> {
        fixture.channel.cancelling.complete(null);
        assertEquals(2, fixture.channel.starts.size());
        var scratch = fixture.channel.starts.getLast();
        assertEquals("replacement", scratch.get("tool"));
        assertEquals("first.ae", scratch.get("path"));
        assertEquals("test_piece_2", scratch.get("name"));
        assertEquals("edited-file-snapshot", scratch.get("snapshot"));
      });
    }
  }

  @Test
  void aModuleSwitchRefusesADesignFileThatDisappearedDuringCancellation() throws Exception {
    try (var fixture = new Fixture()) {
      fixture.channel.nextCatalog().succeed("original", "replacement");
      var activeFile = new AtomicReference<>("first.ae");
      edt(() -> {
        fixture.panel.select(null);
        fixture.panel.activeFile(activeFile::get);
        fixture.panel.designFiles(() -> List.of(Path.of("second.ae")));
        fixture.panel.openDesignFileForDrawing((file, done) -> fail("Unexpected file open"));
        fixture.register("original").requestActivation();
        fixture.channel.cancelling = new CompletableFuture<>();
        fixture.register("replacement").requestActivation();
        assertEquals(1, fixture.channel.cancellations);
        activeFile.set("second.ae");
        fixture.closedFile = "first.ae";
        fixture.channel.cancelling.complete(null);
        assertEquals(1, fixture.channel.starts.size());
        assertEquals("Open first.ae before drawing.", fixture.panel.session().drawingError());
      });
    }
  }

  @Test
  void aModuleSwitchWhoseOpenDesignFileGivesNoTextDoesNotAskForItToBeOpened() throws Exception {
    try (var fixture = new Fixture()) {
      fixture.channel.nextCatalog().succeed("original", "replacement");
      edt(() -> {
        fixture.panel.select(null);
        fixture.panel.activeFile(() -> "piece.ae");
        fixture.register("original").requestActivation();
        fixture.channel.cancelling = new CompletableFuture<>();
        fixture.register("replacement").requestActivation();
        fixture.closedFile = "piece.ae";
        fixture.channel.cancelling.complete(null);
        assertEquals(1, fixture.channel.starts.size());
        assertEquals(
            "Studio couldn’t read piece.ae just now. Choose a drawing tool again.",
            fixture.panel.session().drawingError());
      });
    }
  }

  @Test
  void aHardFailureMakesOnlyTheCurrentCatalogRetryable() throws Exception {
    try (var fixture = new Fixture()) {
      fixture.channel.nextCatalog().succeed("original");
      fixture.assertReady("original");
      fixture.change(() -> fixture.language.check++);
      fixture.channel.nextCatalog().refuse(new IllegalStateException("Tool list unavailable"));
      edt(() -> {
        assertFalse(fixture.panel.loading());
        assertNotNull(fixture.actions.unavailableReason(fixture.startAction()));
        assertNull(fixture.actions.unavailableReason("tools.retry-list"));
        assertNull(fixture.actions.unavailableReason("tools.notice-details"));
        MenuBars.dispatch(fixture.context, "tools.retry-list");
        assertNotNull(fixture.actions.unavailableReason("tools.retry-list"));
      });
      fixture.channel.nextCatalog().succeed("original");
      fixture.assertReady("original");
    }
  }

  @Test
  void toolContentModifiedRetriesAutomaticallyWithoutALanguageChange() throws Exception {
    try (var fixture = new Fixture()) {
      var catalog = fixture.channel.nextCatalog();
      fixture.assertDiscovering();
      for (int refusal = 0; refusal < 3; refusal++) {
        catalog.refuse(contentModified());
        fixture.assertDiscovering();
        catalog = fixture.channel.nextCatalog();
        fixture.assertDiscovering();
      }
      catalog.succeed("current");
      fixture.assertReady("current");
      assertEquals(0, fixture.language.changes);
      assertEquals(4, fixture.channel.requests.get());
      edt(() -> {
        assertTrue(fixture.observations.stream().anyMatch(Observation::loading));
        assertTrue(fixture.observations.stream().anyMatch(state -> state.scratch() == null));
        assertTrue(
            fixture.observations.stream()
                .noneMatch(state ->
                    state.scratch() != null
                        && state
                            .scratch()
                            .toLowerCase(java.util.Locale.ROOT)
                            .contains("content modified")));
      });
    }
  }

  @Test
  void aQueuedOrRunningSolveDefersDrawingToolDiscoveryWithoutASpuriousError() throws Exception {
    try (var fixture = new Fixture()) {
      var catalog = fixture.channel.nextCatalog();
      for (var data :
          List.of(Map.<String, Object>of("start", "42"), Map.<String, Object>of("job", "2"))) {
        catalog.refuse(new ServeRefusal(-32803, "Job running", data));
        fixture.assertDiscovering();
        catalog = fixture.channel.nextCatalog();
      }
      catalog.succeed("current");
      fixture.assertReady("current");
      assertEquals(0, fixture.language.changes);
      assertEquals(3, fixture.channel.requests.get());
      edt(() -> {
        assertTrue(
            fixture.observations.stream()
                .anyMatch(state ->
                    "Drawing tools will load after the current job finishes."
                        .equals(state.scratch())));
        assertTrue(
            fixture.observations.stream()
                .flatMap(state -> state.actions().stream())
                .filter(action ->
                    action.id().equals("tools.retry-list")
                        || action.id().equals("tools.notice-details"))
                .allMatch(action -> action.reason() != null));
      });
    }
  }

  @Test
  void aKitsFindingLeavesTheDesignWaitingForItsCheck() throws Exception {
    try (var fixture = new Fixture()) {
      fixture.channel.nextCatalog().succeed("original");
      fixture.assertReady("original");
      fixture.change(() -> {
        fixture.language.diagnostics = List.of(finding("data/kits/wall.aekit"));
        fixture.language.files = Map.of("piece.ae", 2);
      });
      assertEquals(
          "Drawing tools will load after the design check finishes.", fixture.observe().scratch());

      fixture.change(() -> fixture.language.diagnostics = List.of(finding("piece.ae")));

      assertEquals(
          "Open Findings to see what is preventing the design from loading.",
          fixture.observe().scratch());
    }
  }

  private static LanguageServer.Diagnostic finding(String file) {
    return new LanguageServer.Diagnostic(file, 0, 0, 1, 1, "AE0001", "", "", "A finding.");
  }

  @Test
  void documentVersionsWaitForEveryBoundFileAndNonStaleElementsBeforeRequerying() throws Exception {
    try (var fixture = new Fixture()) {
      fixture.channel.nextCatalog().succeed("original");
      fixture.assertReady("original");
      fixture.change(() -> fixture.language.files = Map.of("piece.ae", 2, "settings.ae", 2));
      fixture.assertWaiting();
      assertEquals(1, fixture.channel.requests.get());

      fixture.change(() -> fixture.language.bound = Map.of("piece.ae", 2));
      fixture.assertWaiting();
      assertEquals(1, fixture.channel.requests.get());

      fixture.change(() -> {
        fixture.language.bound = fixture.language.files;
        fixture.language.snapshot = Optional.of("fresh-bound-snapshot");
        fixture.language.stale = true;
      });
      fixture.assertWaiting();
      assertEquals(1, fixture.channel.requests.get());

      fixture.change(() -> fixture.language.stale = false);
      var fresh = fixture.channel.nextCatalog();
      fixture.assertDiscovering();
      fresh.succeed("fresh");
      fixture.assertReady("fresh");
      assertEquals(2, fixture.channel.requests.get());
    }
  }

  @Test
  void aNewElementsSnapshotRequeriesEvenWhenDocumentVersionsAreUnchanged() throws Exception {
    try (var fixture = new Fixture()) {
      fixture.channel.nextCatalog().succeed("original");
      fixture.assertReady("original");
      fixture.change(() -> fixture.language.snapshot = Optional.of("replacement-snapshot"));
      var replacement = fixture.channel.nextCatalog();
      fixture.assertDiscovering();
      replacement.succeed("replacement");
      fixture.assertReady("replacement");
      fixture.change(() -> {});
      assertEquals(2, fixture.channel.requests.get());
    }
  }

  @Test
  void aFreshCatalogDoesNotMakeASelectionFromAnEarlierCompileEditable() throws Exception {
    try (var fixture = new Fixture()) {
      fixture.channel.nextCatalog().succeed("original");
      fixture.assertReady("original");
      fixture.change(() -> fixture.language.snapshot = Optional.of("new-compile"), false);
      fixture.channel.nextCatalog().succeed("current");
      var actions =
          fixture.observe().actions().stream()
              .filter(action -> action.id().startsWith("tools.start."))
              .toList();
      assertEquals(1, actions.size());
      assertEquals("Wait for the selected element to finish loading.", actions.getFirst().reason());
      edt(fixture::bindSelection);
      fixture.assertReady("current");
      assertEquals(2, fixture.channel.requests.get());
    }
  }

  @Test
  void aRestartInvalidatesDiscoveryAndWaitsForTheNewConnectionToBecomeReady() throws Exception {
    try (var fixture = new Fixture()) {
      fixture.channel.nextCatalog().succeed("original");
      fixture.assertReady("original");
      fixture.change(() -> {
        fixture.language.generation++;
        fixture.language.state = LanguageServer.State.RELOADING;
      });
      fixture.assertWaiting();
      assertEquals(1, fixture.channel.requests.get());
      fixture.change(() -> fixture.language.state = LanguageServer.State.READY);
      var restarted = fixture.channel.nextCatalog();
      fixture.assertDiscovering();
      restarted.succeed("restarted");
      fixture.assertReady("restarted");
      assertEquals(2, fixture.channel.requests.get());
    }
  }

  @Test
  void becomingReadyAgainRequeriesWithoutAConnectionGenerationChange() throws Exception {
    try (var fixture = new Fixture()) {
      fixture.channel.nextCatalog().succeed("original");
      fixture.assertReady("original");
      fixture.change(() -> fixture.language.state = LanguageServer.State.STOPPED);
      fixture.assertWaiting();
      assertEquals(1, fixture.channel.requests.get());
      fixture.change(() -> fixture.language.state = LanguageServer.State.READY);
      fixture.channel.nextCatalog().succeed("rebound");
      fixture.assertReady("rebound");
      assertEquals(1L, fixture.language.generation);
      assertEquals(2, fixture.channel.requests.get());
    }
  }

  @Test
  void successesFromPreviousDocumentVersionsCannotPublishAStaleCatalog() throws Exception {
    staleCatalogCannotPublish(false, false);
  }

  @Test
  void failuresFromPreviousDocumentVersionsCannotReplaceCurrentAvailability() throws Exception {
    staleCatalogCannotPublish(false, true);
  }

  @Test
  void successesFromPreviousConnectionsCannotPublishAStaleCatalog() throws Exception {
    staleCatalogCannotPublish(true, false);
  }

  @Test
  void failuresFromPreviousConnectionsCannotReplaceCurrentAvailability() throws Exception {
    staleCatalogCannotPublish(true, true);
  }

  @Test
  void leavingReadyDiscardsPendingDiscoveryBeforeReturningToTheSameSnapshot() throws Exception {
    for (boolean fail : List.of(false, true)) {
      try (var fixture = new Fixture()) {
        var obsolete = fixture.channel.nextCatalog();
        fixture.change(() -> fixture.language.state = LanguageServer.State.STOPPED);
        fixture.assertWaiting();
        finishObsolete(obsolete, fail);
        fixture.assertWaiting();
        afterRetryWindow();
        assertEquals(1, fixture.channel.requests.get());
        fixture.change(() -> fixture.language.state = LanguageServer.State.READY);
        var current = fixture.channel.nextCatalog();
        fixture.assertDiscovering();
        current.succeed("current");
        fixture.assertReady("current");
        assertEquals(2, fixture.channel.requests.get());
      }
    }
  }

  private static void staleCatalogCannotPublish(boolean restart, boolean fail) throws Exception {
    for (boolean obsoleteFinishesFirst : List.of(true, false)) {
      try (var fixture = new Fixture()) {
        var obsolete = fixture.channel.nextCatalog();
        fixture.change(() -> {
          if (restart) fixture.language.generation++;
          else {
            fixture.language.files = Map.of("piece.ae", 2);
            fixture.language.bound = fixture.language.files;
            fixture.language.snapshot = Optional.of("new-snapshot");
          }
        });
        var current = fixture.channel.nextCatalog();
        if (obsoleteFinishesFirst) {
          finishObsolete(obsolete, fail);
          fixture.assertDiscovering();
        }
        current.succeed("current");
        fixture.assertReady("current");
        if (!obsoleteFinishesFirst) {
          finishObsolete(obsolete, fail);
          fixture.assertReady("current");
        }
        if (fail) afterRetryWindow();
        assertEquals(2, fixture.channel.requests.get());
      }
    }
  }

  private static void finishObsolete(Catalog catalog, boolean fail) {
    if (fail) catalog.refuse(contentModified());
    else catalog.succeed("obsolete");
  }

  @Test
  void closingThePanelCancelsItsAutomaticRetry() throws Exception {
    try (var fixture = new Fixture()) {
      var pending = fixture.channel.nextCatalog();
      var closed = fixture.closeOnNextStateChange();
      pending.refuse(contentModified());
      closed.get(5, TimeUnit.SECONDS);
      int requestsAtClose = fixture.channel.requests.get();
      assertEquals(1, requestsAtClose);
      int changesAtClose = fixture.observationCount();
      afterRetryWindow();
      assertEquals(requestsAtClose, fixture.channel.requests.get());
      assertEquals(changesAtClose, fixture.observationCount());
      assertTrue(fixture.observe().actions().isEmpty());
      fixture.change(() -> fixture.language.generation++);
      assertEquals(requestsAtClose, fixture.channel.requests.get());
    }
  }

  @Test
  void aClosedPanelRejectsLateSuccessesAndContentModifiedFailures() throws Exception {
    for (boolean fail : List.of(false, true)) {
      try (var fixture = new Fixture()) {
        var pending = fixture.channel.nextCatalog();
        fixture.closePanel();
        int changesAtClose = fixture.observationCount();
        if (fail) pending.refuse(contentModified());
        else pending.succeed("late");
        assertTrue(fixture.observe().actions().isEmpty());
        assertEquals(changesAtClose, fixture.observationCount());
        afterRetryWindow();
        assertEquals(1, fixture.channel.requests.get());
        assertTrue(fixture.observe().actions().isEmpty());
        assertEquals(changesAtClose, fixture.observationCount());
      }
    }
  }

  @Test
  void aCheckThatSettlesBeforeTheCatalogLooksAgainKeepsTheChosenDrawing() throws Exception {
    try (var fixture = new Fixture()) {
      var opened = chooseADrawingInAClosedFile(fixture);
      // The published view has a finding, so it stays stale while its check is still unsettled.
      fixture.change(() -> {
        fixture.language.snapshot = Optional.of("opened-file-snapshot");
        fixture.language.stale = true;
      });
      edt(() -> {
        fixture.language.settled = true;
        fixture.closedFile = null;
        // The catalog's next look is queued behind the callback of the opened file.
        fixture.tellListeners();
        opened.get().run();
        assertTrue(fixture.channel.starts.isEmpty());
      });
      fixture.channel.nextCatalog().succeed("original");
      edt(() -> {
        assertEquals(1, fixture.channel.starts.size(), fixture.status);
        assertEquals("opened-file-snapshot", fixture.channel.starts.getFirst().get("snapshot"));
        assertNull(fixture.status);
      });
    }
  }

  @Test
  void aCheckThatEndsBeforeTheCatalogLooksAtItStillStartsTheChosenDrawing() throws Exception {
    try (var fixture = new Fixture()) {
      var opened = chooseADrawingInAClosedFile(fixture);
      edt(() -> {
        fixture.language.stale = true;
        fixture.closedFile = null;
        opened.get().run();
        fixture.language.stale = false;
        // The catalog finds its input as it left it, so it has nothing to publish.
        fixture.tellListeners();
      });
      edt(() -> assertEquals(1, fixture.channel.starts.size(), fixture.status));
      assertEquals(1, fixture.channel.requests.get());
    }
  }

  @Test
  void aKeptDrawingEndsWithAReasonWhenTheEngineStops() throws Exception {
    keptDrawingEndsWith(
        language -> language.state = LanguageServer.State.STOPPED,
        "Start the engine to use this action.");
  }

  @Test
  void aKeptDrawingEndsWithAReasonWhenTheConnectionIsReplaced() throws Exception {
    keptDrawingEndsWith(
        language -> language.generation++, "The drawing tools changed. Choose a tool again.");
  }

  private static void keptDrawingEndsWith(Consumer<MutableLanguage> loss, String reason)
      throws Exception {
    try (var fixture = new Fixture()) {
      keepADrawing(fixture);
      fixture.change(() -> loss.accept(fixture.language));
      edt(() -> assertEquals(reason, fixture.status));
      fixture.change(() -> {
        fixture.language.state = LanguageServer.State.READY;
        fixture.language.stale = false;
      });
      fixture.channel.nextCatalog().succeed("original");
      edt(() -> assertTrue(fixture.channel.starts.isEmpty()));
    }
  }

  @Test
  void aKeptDrawingEndsWithAReasonWhenTheSiteCloses() throws Exception {
    try (var fixture = new Fixture()) {
      keepADrawing(fixture);
      edt(() -> {
        fixture.panel.close();
        assertEquals("This site is closed.", fixture.status);
        assertTrue(fixture.channel.starts.isEmpty());
      });
    }
  }

  @Test
  void aKeptDrawingWhoseFileClosedAgainEndsWithAReason() throws Exception {
    try (var fixture = new Fixture()) {
      keepADrawing(fixture);
      edt(() -> fixture.closedFile = "other.ae");
      fixture.change(() -> fixture.language.stale = false);
      fixture.channel.nextCatalog().succeed("original");
      edt(() -> {
        assertTrue(fixture.channel.starts.isEmpty());
        assertEquals("Open other.ae before drawing.", fixture.status);
      });
    }
  }

  @Test
  void aShapeDrawingChosenWhileAStartIsKeptDropsTheKeptOne() throws Exception {
    keptDrawingIsDropped(fixture -> {
      fixture.panel.startDrawing(
          new ToolSession.HostDraft(
              "Draw outline",
              new ToolClient.Sequence(1, 4, false),
              List.of(),
              (points, done) -> {}));
      fixture.panel.run("tools.cancel");
      assertNull(fixture.panel.session().hostDraft());
    });
  }

  @Test
  void anotherModuleToolChosenWhileAStartIsKeptDropsTheKeptOne() throws Exception {
    keptDrawingIsDropped(fixture -> fixture.register("replacement").requestActivation());
  }

  @Test
  void aModuleToolClosedWhileItsStartIsKeptNeverStarts() throws Exception {
    keptDrawingIsDropped(fixture -> fixture.chosen.close());
  }

  @Test
  void theSameModuleToolChosenAgainKeepsTheStart() throws Exception {
    keptDrawingStarts(fixture -> fixture.chosen.requestActivation());
  }

  @Test
  void aPickOfAnotherElementDropsTheKeptStart() throws Exception {
    keptDrawingIsDropped(
        fixture -> fixture.workspace.select("shed", null, ElementSelection.Origin.PICKED));
  }

  @Test
  void aPickOfTheSameElementAndACaretMoveKeepTheStart() throws Exception {
    keptDrawingStarts(fixture -> {
      fixture.workspace.select("pad", null, ElementSelection.Origin.PICKED);
      fixture.workspace.select("shed");
    });
  }

  @Test
  void aPickDropsAKeptStartThatWasChosenWithNothingSelected() throws Exception {
    try (var fixture = new Fixture()) {
      keepADrawing(fixture, () -> fixture.panel.workspaceSelection(fixture.workspace));
      edt(() -> fixture.workspace.select("shed", null, ElementSelection.Origin.PICKED));
      fixture.change(() -> fixture.language.stale = false);
      fixture.channel.nextCatalog().succeed("original");
      edt(() -> assertTrue(fixture.channel.starts.isEmpty(), fixture.status));
    }
  }

  @Test
  void escapeDropsTheKeptStartAndGoesOnToWhatElseListens() throws Exception {
    keptDrawingIsDropped(fixture -> {
      var window = new JPanel();
      window.add(fixture.view);
      try (var focus = new WorkspaceDrawingKeysTest.Focus()) {
        fixture.panel.watchDrawingEscape(window);
        assertFalse(focus.press(fixture.view, KeyEvent.VK_ENTER), "Return is left alone");
        assertFalse(focus.press(fixture.view, KeyEvent.VK_ESCAPE), "Escape is not consumed");
      }
    });
  }

  private static void keptDrawingIsDropped(Consumer<Fixture> choice) throws Exception {
    afterAChoiceWhileKept(choice, 0);
  }

  private static void keptDrawingStarts(Consumer<Fixture> choice) throws Exception {
    afterAChoiceWhileKept(choice, 1);
  }

  private static void afterAChoiceWhileKept(Consumer<Fixture> choice, int starts) throws Exception {
    try (var fixture = new Fixture()) {
      keepADrawing(
          fixture,
          () -> {
            fixture.language.elements =
                List.of(
                    new LanguageServer.Element(
                        "pad", "earthwork", "earthworks", "piece.ae", 0, 1, null),
                    new LanguageServer.Element(
                        "shed", "earthwork", "earthworks", "piece.ae", 2, 3, null));
            fixture.panel.workspaceSelection(fixture.workspace);
            fixture.workspace.select("pad");
          });
      edt(() -> choice.accept(fixture));
      fixture.change(() -> fixture.language.stale = false);
      fixture.channel.nextCatalog().succeed("original");
      edt(() -> assertEquals(starts, fixture.channel.starts.size(), fixture.status));
    }
  }

  @Test
  void aModuleSwitchThatFinishesDuringACheckStartsWhenTheToolsReturn() throws Exception {
    try (var fixture = new Fixture()) {
      fixture.channel.nextCatalog().succeed("original", "replacement");
      edt(() -> {
        fixture.panel.select(null);
        fixture.panel.activeFile(() -> "first.ae");
        fixture.register("original").requestActivation();
        fixture.channel.cancelling = new CompletableFuture<>();
        fixture.register("replacement").requestActivation();
      });
      // The Inspector has not read its members again, so the chosen selection still stands.
      fixture.change(() -> fixture.language.check++, false);
      edt(() -> {
        fixture.channel.cancelling.complete(null);
        assertEquals(1, fixture.channel.starts.size());
        assertEquals("Loading drawing tools…", fixture.status);
      });
      fixture.channel.nextCatalog().succeed("original", "replacement");
      edt(() -> {
        assertEquals(2, fixture.channel.starts.size(), fixture.status);
        assertEquals("replacement", fixture.channel.starts.getLast().get("tool"));
      });
    }
  }

  @Test
  void aStoppedCheckEndsTheKeptStartWithWhatStoppedIt() throws Exception {
    try (var fixture = new Fixture()) {
      var opened = chooseADrawingInAClosedFile(fixture);
      var covered = fixture.language.bound;
      fixture.change(() -> {
        fixture.language.files = Map.of("piece.ae", 1, "other.ae", 1);
        fixture.language.bound = covered;
        fixture.language.stale = true;
        fixture.closedFile = null;
        opened.get().run();
      });
      var sentence = "Design checks stopped because they took too long.";
      fixture.change(() -> {
        fixture.language.state = LanguageServer.State.PAUSED;
        fixture.language.settled = true;
        fixture.language.stop =
            Optional.of(new LanguageServer.CheckStop(sentence, "time_limit", false));
      });
      edt(() -> assertEquals(sentence, fixture.status));
      // A later edit whose check passes is not the moment the tool was chosen for.
      fixture.change(() -> {
        fixture.language.stop = Optional.empty();
        fixture.language.state = LanguageServer.State.READY;
        fixture.language.files = Map.of("piece.ae", 2, "other.ae", 1);
        fixture.language.bound = fixture.language.files;
        fixture.language.stale = false;
        fixture.language.settled = false;
        fixture.language.check++;
      });
      fixture.channel.nextCatalog().succeed("original");
      edt(() -> assertTrue(fixture.channel.starts.isEmpty()));
    }
  }

  @Test
  void aStoppedCheckLeavesTheToolsOfTheTextThatIsStillCovered() throws Exception {
    try (var fixture = new Fixture()) {
      fixture.channel.nextCatalog().succeed("original");
      edt(() -> assertNull(fixture.actions.unavailableReason(fixture.startAction())));

      fixture.change(() -> {
        fixture.language.state = LanguageServer.State.PAUSED;
        fixture.language.stop =
            Optional.of(
                new LanguageServer.CheckStop(
                    "Design checks stopped because they took too long.", "time_limit", false));
      });

      edt(() -> assertNull(fixture.actions.unavailableReason(fixture.startAction())));
    }
  }

  @Test
  void aCheckThatSettlesWhileAnAnswerIsReadDoesNotLeaveTheToolsLoading() throws Exception {
    try (var fixture = new Fixture()) {
      var list = fixture.channel.nextCatalog();
      edt(() -> {
        fixture.language.stale = true;
        fixture.language.afterCheckingRead =
            () -> {
              fixture.language.afterCheckingRead = () -> {};
              fixture.language.stale = false;
            };
        list.succeed("original");
      });
      // The server tells its listeners once the check has settled.
      edt(fixture::tellListeners);
      fixture.channel.nextCatalog().succeed("original");
      fixture.assertReady("original");
    }
  }

  @Test
  void aResultOfAnEarlierCheckIsNotTheAnswerForAChosenDrawing() throws Exception {
    try (var fixture = new Fixture()) {
      var opened = chooseADrawingInAClosedFile(fixture);
      edt(() -> {
        fixture.language.check++;
        fixture.language.snapshot = Optional.of("checked");
        fixture.closedFile = null;
        // The whole check is over, and the catalog's look at it is still queued.
        fixture.tellListeners();
        opened.get().run();
        assertTrue(fixture.channel.starts.isEmpty());
      });
      fixture.channel.nextCatalog().succeed("original");
      edt(() -> {
        assertEquals(1, fixture.channel.starts.size(), fixture.status);
        assertEquals("checked", fixture.channel.starts.getFirst().get("snapshot"));
      });
    }
  }

  @Test
  void aFailedToolListEndsTheKeptStartAndARetryDoesNotBringItBack() throws Exception {
    try (var fixture = new Fixture()) {
      keepADrawing(fixture);
      fixture.change(() -> fixture.language.stale = false);
      fixture.channel.nextCatalog().refuse(new IllegalStateException("Tool list unavailable"));
      edt(() -> {
        assertEquals("Studio couldn’t load the drawing tools.", fixture.status);
        MenuBars.dispatch(fixture.context, "tools.retry-list");
      });
      fixture.channel.nextCatalog().succeed("original");
      edt(() -> assertTrue(fixture.channel.starts.isEmpty()));
    }
  }

  @Test
  void aModuleSwitchStartsOnTheSelectedElementAsTheCheckLeftIt() throws Exception {
    switchOnASelectedElement(
        fixture -> {},
        fixture -> {
          // The tools answer before the Inspector has read the element again.
          fixture.channel.nextCatalog().succeed("original", "replacement");
          edt(() -> assertEquals(1, fixture.channel.starts.size()));
          edt(fixture::bindSelection);
          assertStartedOnTheNewSnapshot(fixture);
        });
  }

  @Test
  void aModuleSwitchStartsOnTheSelectedElementReadAgainBeforeTheToolsAnswer() throws Exception {
    switchOnASelectedElement(
        fixture -> {},
        fixture -> {
          edt(fixture::bindSelection);
          fixture.channel.nextCatalog().succeed("original", "replacement");
          assertStartedOnTheNewSnapshot(fixture);
        });
  }

  @Test
  void aModuleSwitchWhoseElementTheCheckRemovedSaysSo() throws Exception {
    switchOnASelectedElement(
        fixture -> fixture.language.elements = List.of(),
        fixture -> {
          fixture.channel.nextCatalog().succeed("original", "replacement");
          edt(() -> {
            assertEquals(1, fixture.channel.starts.size());
            assertEquals(
                "sample is no longer in piece.ae. Choose a drawing tool again.",
                fixture.panel.session().drawingError());
          });
        });
  }

  @Test
  void aModuleSwitchOnAnElementThatChangedKindAddsANewOne() throws Exception {
    switchOnASelectedElement(
        fixture -> fixture.selectedKind = Optional.of("another_kind"),
        fixture -> {
          fixture.channel.nextCatalog().succeed("original", "replacement");
          edt(fixture::bindSelection);
          edt(() -> {
            assertEquals(2, fixture.channel.starts.size(), fixture.status);
            var start = fixture.channel.starts.getLast();
            assertEquals("replacement", start.get("tool"));
            assertTrue(start.containsKey("name"), start.toString());
          });
        });
  }

  @Test
  void aModuleSwitchToAToolTheCheckRemovedDoesNotWaitForTheElement() throws Exception {
    switchOnASelectedElement(
        fixture -> {},
        fixture -> {
          fixture.channel.nextCatalog().succeed("original");
          edt(() -> {
            assertEquals(1, fixture.channel.starts.size());
            assertEquals(
                "The drawing tools changed. Choose a tool again.",
                fixture.panel.session().drawingError());
          });
        });
  }

  private static void assertStartedOnTheNewSnapshot(Fixture fixture) throws Exception {
    edt(() -> {
      assertEquals(2, fixture.channel.starts.size(), fixture.panel.session().drawingError());
      var start = fixture.channel.starts.getLast();
      assertEquals("replacement", start.get("tool"));
      assertTrue(start.toString().contains("after-the-check"), start.toString());
    });
  }

  private interface Then {
    void run(Fixture fixture) throws Exception;
  }

  /// Switches tools on the selected element while a check changes the design.
  private static void switchOnASelectedElement(Consumer<Fixture> check, Then then)
      throws Exception {
    try (var fixture = new Fixture()) {
      fixture.channel.nextCatalog().succeed("original", "replacement");
      edt(() -> {
        fixture.language.elements =
            List.of(
                new LanguageServer.Element(
                    "sample", "test_piece", "fixture.test", "piece.ae", 0, 1, null));
        fixture.register("original").requestActivation();
        fixture.channel.cancelling = new CompletableFuture<>();
        fixture.register("replacement").requestActivation();
        assertEquals(1, fixture.channel.starts.size());
      });
      fixture.change(
          () -> {
            fixture.language.check++;
            fixture.language.snapshot = Optional.of("after-the-check");
            check.accept(fixture);
          },
          false);
      edt(() -> fixture.channel.cancelling.complete(null));
      then.run(fixture);
    }
  }

  @Test
  void aRefusedChoiceOfAnotherDiscoveredToolDropsTheKeptStart() throws Exception {
    try (var fixture = new Fixture()) {
      fixture.channel.nextCatalog().succeed("original", "second");
      var opened = new AtomicReference<Runnable>();
      edt(() -> fixture.requestDrawingInClosedFile(opened));
      fixture.change(() -> {
        fixture.language.stale = true;
        fixture.closedFile = null;
        opened.get().run();
        MenuBars.dispatch(fixture.context, discoveredId("second"));
        assertEquals("Drawing tools will load after the design check finishes.", fixture.status);
      });
      fixture.change(() -> fixture.language.stale = false);
      fixture.channel.nextCatalog().succeed("original", "second");
      edt(() -> assertTrue(fixture.channel.starts.isEmpty()));
    }
  }

  @Test
  void aRefusedChoiceToCreateAnElementDropsTheKeptStart() throws Exception {
    keptDrawingIsDropped(fixture -> MenuBars.dispatch(fixture.context, "tools.scratch"));
  }

  @Test
  void aRefusedChoiceOfTheKeptToolKeepsTheStart() throws Exception {
    keptDrawingStarts(fixture -> MenuBars.dispatch(fixture.context, "fixture.test.original"));
  }

  @Test
  void aRefusedActionThatChoosesNoDrawingKeepsTheStart() throws Exception {
    keptDrawingStarts(fixture -> MenuBars.dispatch(fixture.context, "tools.commit"));
  }

  private static String discoveredId(String name) {
    return DiscoveredToolActions.declaredId(
        new ToolClient.ToolInfo(
            "fixture.test",
            name,
            List.of("test_piece"),
            List.of(),
            List.of(),
            List.of(),
            Optional.empty()));
  }

  @Test
  void aFileThatIsOpenIsNotAskedToBeOpened() throws Exception {
    try (var fixture = new Fixture()) {
      keepADrawing(fixture);
      // The editor gives no text while it is busy, though the file is open.
      edt(() -> fixture.closedFile = "other.ae");
      fixture.change(() -> {
        fixture.language.files = Map.of("piece.ae", 1, "other.ae", 1);
        fixture.language.bound = fixture.language.files;
        fixture.language.stale = false;
      });
      fixture.channel.nextCatalog().succeed("original");
      edt(() -> {
        assertTrue(fixture.channel.starts.isEmpty());
        assertEquals(
            "Studio couldn’t read other.ae just now. Choose a drawing tool again.", fixture.status);
      });
    }
  }

  private static AtomicReference<Runnable> chooseADrawingInAClosedFile(Fixture fixture)
      throws Exception {
    return chooseADrawingInAClosedFile(fixture, () -> {});
  }

  private static AtomicReference<Runnable> chooseADrawingInAClosedFile(
      Fixture fixture, Runnable beforeChoosing) throws Exception {
    fixture.channel.nextCatalog().succeed("original");
    fixture.assertReady("original");
    var opened = new AtomicReference<Runnable>();
    edt(() -> {
      beforeChoosing.run();
      fixture.requestDrawingInClosedFile(opened);
    });
    return opened;
  }

  /// Leaves a chosen drawing waiting for the check of the design file it opened.
  private static void keepADrawing(Fixture fixture) throws Exception {
    keepADrawing(fixture, () -> {});
  }

  private static void keepADrawing(Fixture fixture, Runnable beforeChoosing) throws Exception {
    var opened = chooseADrawingInAClosedFile(fixture, beforeChoosing);
    fixture.change(() -> {
      fixture.language.stale = true;
      fixture.closedFile = null;
      opened.get().run();
      assertEquals("Drawing tools will load after the design check finishes.", fixture.status);
    });
  }

  private static ServeRefusal contentModified() {
    return new ServeRefusal(-32801, "Content modified", Map.of());
  }

  private static void afterRetryWindow() throws Exception {
    var elapsed = new CompletableFuture<Void>();
    edt(() -> {
      var timer = new Timer(500, event -> elapsed.complete(null));
      timer.setRepeats(false);
      timer.start();
    });
    elapsed.get(5, TimeUnit.SECONDS);
    edt(() -> {});
  }

  private static void edt(Runnable action) throws Exception {
    SwingUtilities.invokeAndWait(action);
  }

  private record RegisteredAction(String id, String name, String reason) {}

  private record Observation(boolean loading, String scratch, List<RegisteredAction> actions) {}

  private static final class Fixture implements AutoCloseable {
    final MutableLanguage language = new MutableLanguage();
    final ControlledChannel channel = new ControlledChannel();
    final SiteActions actions = new SiteActions();
    final List<Observation> observations = new ArrayList<>();
    ToolPanel panel;
    View3dPane view;
    ActionContext context;
    String status;
    String closedFile;
    final Map<String, String> buffers = new HashMap<>();
    Runnable readBuffer = () -> {};
    final ElementSelection workspace = new ElementSelection();
    Viewport.ToolRegistration chosen;
    final WorkspaceClient.Members recordedMembers;
    Optional<String> selectedKind = Optional.empty();

    Fixture() throws Exception {
      var recorded =
          new RecordedServe(
              Path.of(System.getProperty("studio.root", ".."))
                  .resolve("fixtures/test-extension/recordings"));
      recordedMembers =
          new WorkspaceClient(recorded)
              .members("piece.ae", new WorkspaceEdit.Position(0, 0))
              .join();
      edt(() -> {
        StudioTheme.install(Theme.DARK);
        view = new View3dPane(new SwitchingScene(null), text -> {});
        context =
            new ActionContext() {
              @Override
              public void run(String id) {
                if (actions.has(id)) actions.run(id);
                else panel.run(id);
              }

              @Override
              public String commandLine(String id) {
                return null;
              }

              @Override
              public void status(String message) {
                status = message;
              }

              @Override
              public void clearStatus(String message) {
                if (message.equals(status)) status = null;
              }

              @Override
              public SiteActions siteActions() {
                return actions;
              }

              @Override
              public String unavailableReason(String id) {
                return actions.has(id)
                    ? actions.unavailableReason(id)
                    : panel.unavailableReason(id);
              }
            };
        panel =
            new ToolPanel(
                language.server,
                channel,
                actions,
                context,
                view,
                this::text,
                (edit, done) -> fail("Discovery must not apply document edits"));
        bindSelection();
        panel.onStateChanged(() -> observations.add(snapshot()));
        observations.add(snapshot());
      });
    }

    private String text(String path) {
      readBuffer.run();
      return path.equals(closedFile) ? null : buffers.getOrDefault(path, "original");
    }

    String startAction() {
      return actions.actions().stream()
          .map(action -> action.id())
          .filter(id -> id.startsWith("tools.start."))
          .findFirst()
          .orElseThrow();
    }

    void openScratchDialog(AtomicReference<DialogScaffold> dialog) {
      panel.activeFile(() -> "piece.ae");
      panel.presentDialogs((form, title, modal) -> dialog.set(form));
      MenuBars.dispatch(context, "tools.scratch");
      nameField(dialog.get()).setText("new_piece");
    }

    private static JTextField nameField(DialogScaffold dialog) {
      var pending = new ArrayDeque<Component>();
      pending.add(dialog);
      while (!pending.isEmpty()) {
        var next = pending.removeFirst();
        if (next instanceof JTextField field
            && "New element name".equals(field.getAccessibleContext().getAccessibleName()))
          return field;
        if (next instanceof Container container) pending.addAll(List.of(container.getComponents()));
      }
      throw new AssertionError("Expected the new element name field");
    }

    void requestDrawingInClosedFile(AtomicReference<Runnable> opened) {
      panel.select(null);
      closedFile = "other.ae";
      panel.designFiles(() -> List.of(Path.of("other.ae")));
      panel.openDesignFileForDrawing((file, done) -> {
        assertEquals(Path.of(closedFile), file);
        opened.set(done);
      });
      chosen = register("original");
      chosen.requestActivation();
      assertNotNull(opened.get());
    }

    Viewport.ToolRegistration register(String name) {
      return panel.registerAuthoringTool(
          "fixture.test",
          new Viewport.Tool(
              name,
              ToolPanel.humanTitle(name),
              "Draw a piece.",
              "area",
              name,
              "fixture.test." + name,
              Optional::empty,
              true));
    }

    // The Inspector republishes members after each bound compile, independently of tool discovery.
    void bindSelection() {
      var retained =
          new Retained(
              language.changes + 1L,
              language.snapshot.orElseThrow(),
              language.bound,
              language.stale);
      var current =
          new WorkspaceClient.Members(
              retained,
              selectedKind
                  .map(kind ->
                      new WorkspaceClient.ElementRef(
                          recordedMembers.element().name(),
                          kind,
                          recordedMembers.element().component()))
                  .orElseGet(recordedMembers::element),
              recordedMembers.members(),
              recordedMembers.solved(),
              recordedMembers.presentation(),
              recordedMembers.groups());
      panel.select(
          InspectorTestHooks.memberSelection(
              new WorkspaceClient.ElementTarget("piece.ae", new WorkspaceEdit.Position(0, 0)),
              current,
              false));
    }

    void change(Runnable change) throws Exception {
      change(change, true);
    }

    void change(Runnable change, boolean updateInspector) throws Exception {
      edt(() -> {
        change.run();
        tellListeners();
        if (updateInspector
            && language.state == LanguageServer.State.READY
            && !language.stale
            && language.files.equals(language.bound)) bindSelection();
      });
      edt(() -> {});
    }

    void tellListeners() {
      language.changes++;
      List.copyOf(language.listeners).forEach(Runnable::run);
    }

    private Observation snapshot() {
      return new Observation(
          panel.loading(),
          panel.unavailableReason("tools.scratch"),
          actions.actions().stream()
              .map(action ->
                  new RegisteredAction(
                      action.id(), action.name(), actions.unavailableReason(action.id())))
              .toList());
    }

    Observation observe() throws Exception {
      var result = new AtomicReference<Observation>();
      edt(() -> result.set(snapshot()));
      return result.get();
    }

    int observationCount() throws Exception {
      var result = new AtomicInteger();
      edt(() -> result.set(observations.size()));
      return result.get();
    }

    void assertDiscovering() throws Exception {
      var state = observe();
      assertTrue(state.loading(), state.toString());
      assertUnavailable(state);
    }

    void assertWaiting() throws Exception {
      var state = observe();
      assertFalse(state.loading(), state.toString());
      assertUnavailable(state);
    }

    private static void assertUnavailable(Observation state) {
      assertNotNull(state.scratch(), state.toString());
      assertFalse(
          state.scratch().toLowerCase(java.util.Locale.ROOT).contains("content modified"),
          state.toString());
      assertTrue(
          state.actions().stream().allMatch(action -> action.reason() != null), state.toString());
    }

    void assertReady(String name) throws Exception {
      var state = observe();
      assertFalse(state.loading(), state.toString());
      assertNull(state.scratch(), state.toString());
      // The registry also holds the drawing notice's recovery commands, independent of discovery.
      var discovered =
          state.actions().stream()
              .filter(action ->
                  action.id().startsWith("tools.start.") || action.id().startsWith("tools.solve."))
              .toList();
      assertEquals(1, discovered.size(), state.toString());
      var action = discovered.getFirst();
      assertTrue(action.id().startsWith("tools.start."), action.toString());
      assertEquals(ToolPanel.humanTitle(name), action.name());
      assertNull(action.reason(), action.toString());
    }

    CompletableFuture<Void> closeOnNextStateChange() throws Exception {
      var closed = new CompletableFuture<Void>();
      edt(() ->
          panel.onStateChanged(() -> {
            observations.add(snapshot());
            panel.onStateChanged(() -> observations.add(snapshot()));
            panel.close();
            closed.complete(null);
          }));
      return closed;
    }

    void closePanel() throws Exception {
      edt(panel::close);
    }

    @Override
    public void close() {
      try {
        SwingUtilities.invokeAndWait(() -> {
          panel.close();
          view.close();
          actions.close();
        });
      } catch (InterruptedException failure) {
        Thread.currentThread().interrupt();
        throw new AssertionError("Interrupted while closing discovery UI", failure);
      } catch (java.lang.reflect.InvocationTargetException failure) {
        throw new AssertionError("Could not close discovery UI", failure.getCause());
      }
    }
  }

  private static final class MutableLanguage {
    LanguageServer.State state = LanguageServer.State.READY;
    long generation = 1;
    long check;
    Optional<LanguageServer.DesignCheck> completedCheck = Optional.empty();
    Map<String, Integer> files = Map.of("piece.ae", 1);
    Map<String, Integer> bound = files;
    Optional<String> snapshot = Optional.of("initial-snapshot");
    boolean stale;
    // A stale view whose check has ended, as one with findings.
    boolean settled;
    Optional<LanguageServer.CheckStop> stop = Optional.empty();
    // Lets a test change the server between two reads, as its reader thread can.
    Runnable afterCheckingRead = () -> {};
    List<LanguageServer.Element> elements = List.of();
    List<LanguageServer.Diagnostic> diagnostics = List.of();
    int changes;
    final List<Runnable> listeners = new ArrayList<>();
    final LanguageServer server =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    switch (method.getName()) {
                      case "state" -> state;
                      case "connectionGeneration" -> generation;
                      case "designCheckRevision" -> check;
                      case "completedDesignCheck" -> completedCheck;
                      case "fileVersions" -> files;
                      case "elementVersions" -> bound;
                      case "elementsSnapshot" -> snapshot;
                      case "elementsStale" -> stale;
                      case "checkingDesign" -> {
                        boolean checking = state == LanguageServer.State.READY && stale && !settled;
                        afterCheckingRead.run();
                        yield checking;
                      }
                      case "checkStop" -> stop;
                      case "diagnostics" -> diagnostics;
                      case "elements" -> elements;
                      case "onChange" -> {
                        var listener = (Runnable) args[0];
                        listeners.add(listener);
                        yield (Runnable) () -> listeners.remove(listener);
                      }
                      default -> throw new UnsupportedOperationException(method.getName());
                    });
  }

  private record Catalog(CompletableFuture<Object> tools) {
    void succeed(String... names) {
      tools.complete(
          Map.of("tools", List.of(names).stream().map(ToolDiscoveryTest::toolReply).toList()));
    }

    void refuse(Throwable failure) {
      tools.completeExceptionally(failure);
    }
  }

  private static Object toolReply(String name) {
    return Map.of(
        "component",
        "fixture.test",
        "name",
        name,
        "kinds",
        List.of("test_piece"),
        "picks",
        List.of(),
        "ranges",
        List.of(),
        "handles",
        List.of(Map.of("name", "points", "axes", List.of("x", "z"), "snap", 1000L)));
  }

  private static final class ControlledChannel implements ServeChannel {
    final AtomicInteger requests = new AtomicInteger();
    final BlockingQueue<CompletableFuture<Object>> tools = new LinkedBlockingQueue<>();
    final List<Map<String, Object>> starts = new ArrayList<>();
    CompletableFuture<Object> cancelling = CompletableFuture.completedFuture(null);
    int cancellations;
    long generation;

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      if (method.equals("ae/tool/begin") || method.equals("ae/tool/scratch")) {
        starts.add(params);
        return CompletableFuture.completedFuture(
            Map.of(
                "session",
                Integer.toString(starts.size()),
                "handles",
                List.of(),
                "overlay",
                List.of(),
                "picks",
                List.of(),
                "ranges",
                List.of()));
      }
      if (method.equals("ae/tool/cancel")) {
        cancellations++;
        return cancelling;
      }
      assertTrue(params == null || params.isEmpty(), "Discovery lists have no parameters");
      var future = new CompletableFuture<Object>();
      switch (method) {
        case "ae/tool/list" -> tools.add(future);
        default -> throw new AssertionError("Unexpected discovery request: " + method);
      }
      requests.incrementAndGet();
      return future;
    }

    @Override
    public long generation() {
      return generation;
    }

    Catalog nextCatalog() throws Exception {
      var toolList = tools.poll(5, TimeUnit.SECONDS);
      assertNotNull(toolList, "Expected an automatic tool discovery request");
      return new Catalog(toolList);
    }

    @Override
    public boolean notify(String method, Map<String, Object> params, Object coalesceKey) {
      throw new AssertionError("Discovery must not send notifications: " + method);
    }

    @Override
    public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      return () -> {};
    }
  }
}
