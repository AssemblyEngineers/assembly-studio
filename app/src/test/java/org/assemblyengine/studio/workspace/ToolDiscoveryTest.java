package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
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
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.serve.Retained;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.View3dPane;
import org.junit.jupiter.api.Test;

class ToolDiscoveryTest {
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
    final WorkspaceClient.Members recordedMembers;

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
        var context =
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
              public void status(String message) {}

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
                path -> "original",
                (edit, done) -> fail("Discovery must not apply document edits"));
        bindSelection();
        panel.onStateChanged(() -> observations.add(snapshot()));
        observations.add(snapshot());
      });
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
              recordedMembers.element(),
              recordedMembers.members(),
              recordedMembers.solved(),
              recordedMembers.presentation(),
              recordedMembers.groups());
      panel.select(
          new ElementInspector.MemberSelection(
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
        language.changes++;
        List.copyOf(language.listeners).forEach(Runnable::run);
        if (updateInspector
            && language.state == LanguageServer.State.READY
            && !language.stale
            && language.files.equals(language.bound)) bindSelection();
      });
      edt(() -> {});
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
    Map<String, Integer> files = Map.of("piece.ae", 1);
    Map<String, Integer> bound = files;
    Optional<String> snapshot = Optional.of("initial-snapshot");
    boolean stale;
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
                      case "fileVersions" -> files;
                      case "elementVersions" -> bound;
                      case "elementsSnapshot" -> snapshot;
                      case "elementsStale" -> stale;
                      case "checkingDesign" -> state == LanguageServer.State.READY && stale;
                      case "onChange" -> {
                        var listener = (Runnable) args[0];
                        listeners.add(listener);
                        yield (Runnable) () -> listeners.remove(listener);
                      }
                      default -> throw new UnsupportedOperationException(method.getName());
                    });
  }

  private record Catalog(CompletableFuture<Object> tools) {
    void succeed(String name) {
      tools.complete(toolReply(name));
    }

    void refuse(Throwable failure) {
      tools.completeExceptionally(failure);
    }
  }

  private static Object toolReply(String name) {
    return Map.of(
        "tools",
        List.of(
            Map.of(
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
                List.of(Map.of("name", "points", "axes", List.of("x", "z"), "snap", 1000L)))));
  }

  private static final class ControlledChannel implements ServeChannel {
    final AtomicInteger requests = new AtomicInteger();
    final BlockingQueue<CompletableFuture<Object>> tools = new LinkedBlockingQueue<>();

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      assertTrue(params == null || params.isEmpty(), "Discovery lists have no parameters");
      var future = new CompletableFuture<Object>();
      switch (method) {
        case "ae/tool/list" -> tools.add(future);
        default -> throw new AssertionError("Unexpected discovery request: " + method);
      }
      requests.incrementAndGet();
      return future;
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
