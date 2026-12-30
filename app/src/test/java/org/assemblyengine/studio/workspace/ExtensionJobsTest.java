package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Stream;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.extensions.ExtensionCalls;
import org.assemblyengine.studio.extensions.ExtensionCalls.Notice;
import org.assemblyengine.studio.extensions.WorldModuleFiles;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.editor.DesignDocuments;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.EditorTestHooks;
import org.assemblyengine.studio.workspace.extension.ExtensionJobs;
import org.assemblyengine.studio.workspace.extension.ExtensionTestHooks;
import org.assemblyengine.studio.workspace.review.JobPreviews;
import org.assemblyengine.studio.workspace.review.ReviewTestHooks;
import org.assemblyengine.studio.workspace.run.RunLog;
import org.assemblyengine.studio.workspace.site.EngineReadiness;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class ExtensionJobsTest {
  private static final String COMPONENT = "fixture.gate";
  private static final String JOB =
      "3f5a0b8c2d9e41766b0c8a1d5e7f92a4c1b3d6e8f0a2c4e6b8d0f1a3c5e7b9d2";
  private static final Jobs.Request REQUEST =
      new Jobs.Request("profile", Map.of("path", "decks.ae", "line", "0", "character", "0"));
  private final Channel channel = new Channel();
  private final BlockingQueue<Jobs.Update> updates = new LinkedBlockingQueue<>();
  private final BlockingQueue<Boolean> changes = new LinkedBlockingQueue<>();
  private String activeLabel;
  private final List<String> notices = new ArrayList<>();
  private Notice currentProblem;
  private final AtomicLong generation = new AtomicLong();
  private final List<LanguageServer.Element> elements = new ArrayList<>();
  private final AtomicBoolean outdated = new AtomicBoolean();
  private final AtomicBoolean checking = new AtomicBoolean();
  private final AtomicReference<LanguageServer.State> nowIn = new AtomicReference<>();
  private final AtomicReference<Runnable> checkListener = new AtomicReference<>();
  private final AtomicReference<Map<String, Integer>> versions =
      new AtomicReference<>(Map.of("site.ae", 1));
  private final AtomicLong sourceRevision = new AtomicLong();
  private final List<String> savedOutside = new ArrayList<>();
  private final List<LanguageServer.Diagnostic> findings = new ArrayList<>();
  private final RunLog runs = new RunLog();
  private final JobPreviews previews = ReviewTestHooks.jobPreviews(Path.of("/site"));
  private final List<String> completed = new ArrayList<>();
  private final List<Boolean> callbackThreads = new ArrayList<>();
  private ExtensionJobs jobs;
  private EditorPanel editor;
  @TempDir Path directory;
  private Jobs.OwnedJob handle;

  @BeforeEach
  void openEditor() throws Exception {
    Files.writeString(directory.resolve("site.ae"), "original\n");
    var site = DemoSite.openLocal(directory);
    editor =
        ui(() -> {
          StudioTheme.install(Theme.DARK);
          return new EditorPanel(site, ignored -> {}, ignored -> null);
        });
  }

  @AfterEach
  void close() throws Exception {
    ui(() -> {
      if (jobs != null) jobs.close();
      editor.disposeNow();
      return null;
    });
  }

  private void open(JobClient client) throws Exception {
    open(client, editor);
  }

  private void open(JobClient client, DesignDocuments documents) throws Exception {
    ui(() -> {
      jobs =
          ExtensionTestHooks.extensionJobs(
              COMPONENT,
              client,
              documents,
              runs,
              previews,
              text -> {
                callbackThreads.add(SwingUtilities.isEventDispatchThread());
                notices.add(text);
              },
              this::problem,
              id -> {
                callbackThreads.add(SwingUtilities.isEventDispatchThread());
                completed.add(id);
              },
              () -> {
                callbackThreads.add(SwingUtilities.isEventDispatchThread());
                activeLabel = jobs.activeJob();
                changes.add(jobs.busy());
              });
      return null;
    });
  }

  private void problem(Notice problem) {
    assertTrue(SwingUtilities.isEventDispatchThread());
    currentProblem = problem;
  }

  private void start(Jobs.Request request) throws Exception {
    ui(() -> {
      handle = jobs.start(request);
      assertEquals("pending", handle.current().state());
      handle.follow(update -> {
        callbackThreads.add(SwingUtilities.isEventDispatchThread());
        updates.add(update);
      });
      return null;
    });
  }

  private Call listed() throws Exception {
    answerSolverList(channel.next("ae/job/list"));
    return channel.next("ae/job/start");
  }

  private void answerSolverList(Call list) {
    assertNull(list.params());
    list.answer(
        Map.of(
            "jobs",
            List.of(Map.of("component", COMPONENT, "name", "profile", "kinds", List.of("deck")))));
  }

  private Call running() throws Exception {
    var start = listed();
    start.answer(Map.of("job", JOB, "directory", ".ae/jobs/" + JOB + "/"));
    var result = channel.next("ae/job/result");
    assertEquals(Map.of("job", JOB), result.params());
    await(update -> update.state().equals("running"));
    return result;
  }

  private Jobs.Update await(Predicate<Jobs.Update> expected) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (true) {
      var update = updates.poll(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
      assertNotNull(update, "The expected job observation was not delivered.");
      if (expected.test(update)) return update;
    }
  }

  private void awaitIdle() throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (true) {
      var busy = changes.poll(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
      assertNotNull(busy, "The owned job did not release the site.");
      if (!busy) return;
    }
  }

  private static <T> T ui(Supplier<T> task) throws Exception {
    var value = new AtomicReference<T>();
    SwingUtilities.invokeAndWait(() -> value.set(task.get()));
    return value.get();
  }

  private static Map<String, Object> result(String outcome, Object edit) {
    var reply = new HashMap<String, Object>();
    reply.put("job", JOB);
    reply.put("outcome", outcome);
    reply.put("files", List.of());
    reply.put("report", Map.of("summary", "Solver report.", "stops", List.of()));
    reply.put("edit", edit);
    return reply;
  }

  private static Object edit() {
    var service = new RecordedServe(Path.of(System.getProperty("studio.root", "."), "demo/serve"));
    return org.assemblyengine.studio.json.Json.object(
            service.request("ae/job/result", Map.of("job", JOB)).join())
        .get("edit");
  }

  @Test
  void recordedResultOffersReviewWithoutApplyingAndAllCallbacksUseEdt() throws Exception {
    open(
        new JobClient(
            new RecordedServe(Path.of(System.getProperty("studio.root", "."), "demo/serve"))));
    start(REQUEST);
    var done = await(update -> update.state().equals("done"));
    ui(() -> {
      assertFalse(jobs.busy());
      assertEquals(List.of(JOB), completed);
      assertEquals("Solved 2 of 2 spans.", done.report().orElseThrow().summary());
      assertEquals(RunLog.State.FINISHED, runs.selected().state());
      assertFalse(done.message().contains(done.report().orElseThrow().summary()));
      assertTrue(notices.contains(done.message()));
      var data = handle.proposedData().orElseThrow();
      assertTrue(data.pending());
      assertThrows(IllegalStateException.class, () -> data.read(256));
      assertTrue(callbackThreads.stream().allMatch(Boolean::booleanValue));
      jobs.cancelRunning();
      assertEquals(done, handle.current());
      return null;
    });
  }

  @Test
  void nameTargetPinsRetainedCoordinatesAndNeverFallsBackIfTheBindingChanges() throws Exception {
    String snapshot = "de".repeat(32);
    var target = new LanguageServer.ElementKey("design.ae", 12, 7, snapshot);
    var binding = new AtomicReference<>(target);
    var dated = new AtomicInteger();
    var service =
        (LanguageServer)
            java.lang.reflect.Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (owner, method, args) ->
                    switch (method.getName()) {
                      case "state" -> LanguageServer.State.READY;
                      case "connectionGeneration", "designSourceRevision" -> 0L;
                      case "checkingDesign" -> false;
                      case "retainedTarget" -> {
                        assertEquals("terrace", args[0]);
                        yield java.util.Optional.ofNullable(binding.get());
                      }
                      case "request", "subscribe" -> protocolCall(owner, method, args);
                      case "dateDesigns" -> {
                        dated.incrementAndGet();
                        yield CompletableFuture.completedFuture(List.of());
                      }
                      default -> throw new AssertionError(method);
                    });
    ui(() -> {
      jobs =
          new ExtensionJobs(
              COMPONENT,
              service,
              editor,
              runs,
              previews,
              notices::add,
              this::problem,
              completed::add,
              () -> {});
      return null;
    });
    var request = Jobs.Request.forElement("profile", "terrace");
    start(request);
    var list = channel.next("ae/job/list");
    binding.set(null);
    answerSolverList(list);
    assertTrue(await(u -> u.state().equals("failed")).report().isEmpty());
    ui(() -> {
      assertThrows(IllegalStateException.class, () -> jobs.start(request));
      return null;
    });
    assertTrue(channel.calls.isEmpty());
    binding.set(target);
    start(request);
    var call = listed();
    // The solve that reached the engine had the site's design files dated first.
    assertEquals(1, dated.get());
    assertEquals(
        Map.of(
            "path",
            "design.ae",
            "start",
            Map.of("line", 12L, "character", 7L),
            "snapshot",
            snapshot),
        call.params().get("target"));
    call.answer(Map.of("job", JOB, "directory", ".ae/jobs/" + JOB + "/"));
    channel.next("ae/job/result").answer(result("done", edit()));
    await(u -> u.report().isPresent());
  }

  @Test
  void designFindingsDoNotRefuseLocallySoTheEngineDecidesAndItsRefusalReadsPlainly()
      throws Exception {
    String snapshot = "de".repeat(32);
    var target = new LanguageServer.ElementKey("pad.ae", 3, 0, snapshot);
    ui(() -> {
      jobs =
          new ExtensionJobs(
              COMPONENT,
              language(LanguageServer.State.PAUSED, target, false),
              editor,
              runs,
              previews,
              notices::add,
              this::problem,
              completed::add,
              () -> {});
      return null;
    });
    start(Jobs.Request.forElement("profile", "pad"));
    var call = listed();
    assertEquals(
        Map.of(
            "path", "pad.ae", "start", Map.of("line", 3L, "character", 0L), "snapshot", snapshot),
        call.params().get("target"));
    call.future()
        .completeExceptionally(
            new org.assemblyengine.studio.lsp.ServeRefusal(-32801, "Content modified", Map.of()));
    assertEquals(
        "The design changed before the solve could start.",
        await(update -> update.state().equals("failed")).message());
  }

  @ParameterizedTest
  @ValueSource(strings = {"legacy directory", "legacy file", "orphan owner"})
  void storeAdmissionRefusalIsTerminalAndAppearsAtTheCallingSolve(String kind) throws Exception {
    boolean orphan = kind.equals("orphan owner");
    String path =
        orphan ? "data/stores/fixture.infrastructure/renamed" : ".ae/stores/fixture.infrastructure";
    Path entry = directory.resolve(path);
    Files.createDirectories(entry.getParent());
    if (kind.equals("legacy file")) Files.writeString(entry, "keep");
    else Files.createDirectory(entry);
    String message =
        orphan
            ? "Orphan solver store "
                + path
                + "/: rename the element back or deliberately delete the directory."
            : "Move .ae/stores/fixture.infrastructure/ to data/stores/fixture.infrastructure/ by hand.";
    var refusal = new ServeRefusal(-32803, message, Map.of("code", orphan ? "AE8028" : "AE8027"));
    open(new JobClient(channel));
    start(REQUEST);
    listed().future().completeExceptionally(refusal);
    var failed = await(update -> update.state().equals(orphan ? "failed" : "legacy-store"));
    assertFalse(failed.message().contains(path));
    ui(() -> {
      assertEquals(refusal.details(), currentProblem.details());
      assertFalse(jobs.busy());
      assertTrue(completed.isEmpty());
      assertTrue(handle.proposedData().isEmpty());
      assertTrue(channel.listeners.isEmpty());
      assertTrue(channel.calls.isEmpty(), "No job/result or cleanup request without a job id");
      return null;
    });
    if (kind.equals("legacy file")) assertEquals("keep", Files.readString(entry));
    else assertTrue(Files.isDirectory(entry));
  }

  @Test
  void onlyAnEngineThatCannotReceiveTheStartOrAnUnknownElementRefusesLocally() throws Exception {
    var target = new LanguageServer.ElementKey("pad.ae", 3, 0, "de".repeat(32));
    var refusals = new ArrayList<String>();
    for (var language :
        List.of(
            language(LanguageServer.State.RELOADING, target, false),
            language(LanguageServer.State.STOPPED, target, false),
            language(LanguageServer.State.UNAVAILABLE, target, false),
            language(LanguageServer.State.PAUSED, null, false))) {
      ui(() -> {
        var owned =
            new ExtensionJobs(
                COMPONENT,
                language,
                editor,
                runs,
                previews,
                notices::add,
                this::problem,
                completed::add,
                () -> {});
        var refusal =
            assertThrows(
                ExtensionCalls.Refusal.class,
                () -> owned.start(Jobs.Request.forElement("profile", "pad")));
        assertEquals(refusal.getMessage(), currentProblem.message(), "the solve says why");
        // Thrown out of the module's action, the refusal is its sentence only: no failure.
        var reports = new ArrayList<Notice>();
        var reporter = ExtensionCalls.listen(COMPONENT, reports::add);
        try {
          ExtensionCalls.run(
              COMPONENT,
              "action solve",
              () -> {
                throw refusal;
              });
        } finally {
          reporter.close();
        }
        assertEquals(List.of(), reports);
        refusals.add(refusal.getMessage());
        owned.close();
        return null;
      });
    }
    assertEquals(
        List.of(
            EngineReadiness.STARTING,
            EngineReadiness.NOT_RUNNING,
            EngineReadiness.NOT_RUNNING,
            "Studio couldn’t find a unique element named pad."),
        refusals);
    assertTrue(channel.calls.isEmpty());
  }

  private LanguageServer language(
      LanguageServer.State state, LanguageServer.ElementKey target, boolean checking) {
    return language(state, target, new AtomicBoolean(checking));
  }

  private LanguageServer language(
      LanguageServer.State state, LanguageServer.ElementKey target, AtomicBoolean checking) {
    return (LanguageServer)
        java.lang.reflect.Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (owner, method, args) ->
                switch (method.getName()) {
                  case "state" -> nowIn.get() != null ? nowIn.get() : state;
                  case "connectionGeneration" -> generation.get();
                  case "designSourceRevision" -> sourceRevision.get();
                  case "diagnostics" -> List.copyOf(findings);
                  case "fileVersions" -> versions.get();
                  case "onChange" -> {
                    checkListener.set((Runnable) args[0]);
                    yield (Runnable) () -> checkListener.set(null);
                  }
                  case "checkingDesign" -> checking.get();
                  case "designCurrent" -> !checking.get() && !outdated.get();
                  case "retainedTarget" -> java.util.Optional.ofNullable(target);
                  case "elements" -> List.copyOf(elements);
                  case "request", "subscribe" -> protocolCall(owner, method, args);
                  case "dateDesigns" -> {
                    if (!savedOutside.isEmpty()) sourceRevision.incrementAndGet();
                    yield CompletableFuture.completedFuture(List.copyOf(savedOutside));
                  }
                  default -> throw new AssertionError(method);
                });
  }

  private Object protocolCall(Object owner, java.lang.reflect.Method method, Object[] args)
      throws Throwable {
    if (method.getName().equals("request") && args.length == 3)
      return java.lang.reflect.InvocationHandler.invokeDefault(owner, method, args);
    return ServeChannel.class
        .getMethod(method.getName(), method.getParameterTypes())
        .invoke(channel, args);
  }

  @Test
  void argumentsTranslateOnlyToFixedComponentSolverAndTarget() throws Exception {
    open(new JobClient(channel));
    var snapshot = "ab".repeat(32);
    start(
        new Jobs.Request(
            "profile",
            Map.of(
                "path", "design/decks.ae", "line", "12", "character", "7", "snapshot", snapshot)));
    var call = listed();
    assertEquals(
        Map.of(
            "component",
            COMPONENT,
            "solver",
            "profile",
            "target",
            Map.of(
                "path",
                "design/decks.ae",
                "start",
                Map.of("line", 12L, "character", 7L),
                "snapshot",
                snapshot)),
        call.params());
    ui(() -> {
      jobs.close();
      return null;
    });
    call.answer(Map.of("job", JOB, "directory", ".ae/jobs/" + JOB + "/"));
    channel.next("ae/job/cancel").answer(null);
  }

  @Test
  void malformedAndUnexpectedArgumentsAreExplainedBeforeAnyRequest() throws Exception {
    open(new JobClient(channel));
    var bad = new ArrayList<Map<String, String>>();
    bad.add(Map.of());
    for (var entry :
        Map.of(
                "path",
                "../outside.ae",
                "line",
                "-1",
                "character",
                "1.0",
                "snapshot",
                "bad",
                "command",
                "apply")
            .entrySet()) {
      var args = new HashMap<>(REQUEST.arguments());
      args.put(entry.getKey(), entry.getValue());
      bad.add(args);
    }
    for (var path :
        List.of("/outside.ae", "a//b.ae", "a/./b.ae", "C:/a.ae", "a\\b.ae", "a\nb.ae")) {
      var args = new HashMap<>(REQUEST.arguments());
      args.put("path", path);
      bad.add(args);
    }
    for (var line : List.of("", "+1", "2147483648", " 1")) {
      var args = new HashMap<>(REQUEST.arguments());
      args.put("line", line);
      bad.add(args);
    }
    ui(() -> {
      for (var args : bad) {
        var failure =
            assertThrows(
                IllegalArgumentException.class,
                () -> jobs.start(new Jobs.Request("profile", args)));
        assertFalse(failure.getMessage().isBlank());
      }
      assertThrows(
          IllegalArgumentException.class,
          () -> jobs.start(new Jobs.Request(JOB, REQUEST.arguments())));
      assertFalse(jobs.busy());
      return null;
    });
    assertTrue(channel.calls.isEmpty());
  }

  @Test
  void unavailableLanguageServiceAndClosedAdapterRejectStart() throws Exception {
    ui(() -> {
      jobs =
          new ExtensionJobs(
              COMPONENT,
              (LanguageServer) null,
              editor,
              runs,
              previews,
              notices::add,
              this::problem,
              completed::add,
              () -> {});
      assertTrue(
          assertThrows(IllegalStateException.class, () -> jobs.start(REQUEST))
              .getMessage()
              .contains("engine"));
      jobs.close();
      assertTrue(
          assertThrows(IllegalStateException.class, () -> jobs.start(REQUEST))
              .getMessage()
              .contains("closed"));
      return null;
    });
  }

  @Test
  void savesAllModifiedDesignsAndWaitsForTheCheckBeforeStartingTheNamedSolver() throws Exception {
    var second = Files.writeString(directory.resolve("second.ae"), "second original\n");
    var notes = Files.writeString(directory.resolve("notes.txt"), "original notes\n");
    editDesign("site.ae", "saved before solving\n");
    editDesign("second.ae", "also saved before solving\n");
    editDesign("notes.txt", "unsaved notes\n");
    var saveDeliveries = new LinkedBlockingQueue<Runnable>();
    var waiting = new AtomicBoolean(true);
    var checkListener = new AtomicReference<Runnable>();
    var checked =
        new AtomicReference<>(new LanguageServer.ElementKey("site.ae", 0, 0, "aa".repeat(32)));
    var service =
        (LanguageServer)
            java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (owner, method, args) ->
                    switch (method.getName()) {
                      case "state" -> LanguageServer.State.READY;
                      case "fileVersions" -> Map.of("site.ae", 2, "second.ae", 2);
                      case "connectionGeneration", "designSourceRevision" -> 0L;
                      case "checkingDesign" -> waiting.get();
                      case "onChange" -> {
                        checkListener.set((Runnable) args[0]);
                        yield (Runnable) () -> checkListener.set(null);
                      }
                      case "retainedTarget" ->
                          waiting.get()
                              ? java.util.Optional.empty()
                              : java.util.Optional.of(checked.get());
                      case "request", "subscribe" -> protocolCall(owner, method, args);
                      case "dateDesigns" -> CompletableFuture.completedFuture(List.of());
                      default -> throw new AssertionError(method);
                    });
    ui(() -> {
      EditorTestHooks.saveDelivery(editor, saveDeliveries::add);
      jobs =
          new ExtensionJobs(
              COMPONENT,
              service,
              editor,
              runs,
              previews,
              notices::add,
              this::problem,
              completed::add,
              () -> {});
      return null;
    });
    start(Jobs.Request.forElement("profile", "pad"));
    answerSolverList(channel.next("ae/job/list"));
    for (int i = 0; i < 2; i++) {
      Runnable deliver = saveDeliveries.poll(5, TimeUnit.SECONDS);
      assertNotNull(deliver);
      SwingUtilities.invokeAndWait(deliver);
    }
    assertEquals("saved before solving\n", Files.readString(directory.resolve("site.ae")));
    assertEquals("also saved before solving\n", Files.readString(second));
    assertEquals("original notes\n", Files.readString(notes));
    assertTrue(ui(editor::dirty), "the non-design tab was not saved");
    assertFalse(ui(editor::hasUnsavedDesignFiles));
    assertTrue(channel.calls.isEmpty(), "no start until the post-save check finishes");
    String snapshot = "bb".repeat(32);
    checked.set(new LanguageServer.ElementKey("site.ae", 0, 0, snapshot));
    waiting.set(false);
    checkListener.get().run();
    var call = channel.next("ae/job/start");
    assertEquals(
        Map.of(
            "path", "site.ae", "start", Map.of("line", 0L, "character", 0L), "snapshot", snapshot),
        call.params().get("target"));
    call.answer(Map.of("job", JOB, "directory", ".ae/jobs/" + JOB + "/"));
    channel.next("ae/job/result").answer(result("done", edit()));
    await(update -> update.report().isPresent());
  }

  /// A check in flight with every design file saved, as after Studio's own save or a change on
  /// disk, holds no binding to name the element in, whether it began before Solve was pressed or
  /// just after. Solve waits for it and then starts, rather than refusing or calling the element
  /// changed.
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aCheckInFlightWithNothingUnsavedDelaysTheStartUntilItSettles(boolean beforeThePress)
      throws Exception {
    var waiting = new AtomicBoolean(beforeThePress);
    var checkListener = new AtomicReference<Runnable>();
    var snapshot = new AtomicReference<>("ab".repeat(32));
    var service =
        (LanguageServer)
            java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (owner, method, args) ->
                    switch (method.getName()) {
                      case "state" -> LanguageServer.State.READY;
                      case "fileVersions" -> Map.of("pad.ae", 1);
                      case "connectionGeneration", "designSourceRevision" -> 0L;
                      case "checkingDesign" -> waiting.get();
                      case "onChange" -> {
                        checkListener.set((Runnable) args[0]);
                        yield (Runnable) () -> checkListener.set(null);
                      }
                      case "retainedTarget" ->
                          waiting.get()
                              ? java.util.Optional.empty()
                              : java.util.Optional.of(
                                  new LanguageServer.ElementKey("pad.ae", 3, 0, snapshot.get()));
                      case "request", "subscribe" -> protocolCall(owner, method, args);
                      case "dateDesigns" -> CompletableFuture.completedFuture(List.of());
                      default -> throw new AssertionError(method);
                    });
    ui(() -> {
      jobs =
          new ExtensionJobs(
              COMPONENT,
              service,
              editor,
              runs,
              previews,
              notices::add,
              this::problem,
              completed::add,
              () -> {});
      assertFalse(editor.hasUnsavedDesignFiles());
      return null;
    });
    start(Jobs.Request.forElement("profile", "pad"));
    waiting.set(true);
    answerSolverList(channel.next("ae/job/list"));
    SwingUtilities.invokeAndWait(() -> {});
    assertTrue(channel.calls.isEmpty(), "no start until the check settles");
    assertTrue(ui(jobs::busy), "the solve is held, not refused");
    snapshot.set("cd".repeat(32));
    waiting.set(false);
    SwingUtilities.invokeAndWait(() -> checkListener.get().run());
    var call = channel.next("ae/job/start");
    assertEquals(
        Map.of(
            "path",
            "pad.ae",
            "start",
            Map.of("line", 3L, "character", 0L),
            "snapshot",
            snapshot.get()),
        call.params().get("target"));
    call.answer(Map.of("job", JOB, "directory", ".ae/jobs/" + JOB + "/"));
    channel.next("ae/job/result").answer(result("done", edit()));
    await(update -> update.report().isPresent());
  }

  @Test
  void aSaveConflictReportsTheFileAndPreventsTheSolverFromStarting() throws Exception {
    editDesign("site.ae", "unsaved editor text\n");
    Files.writeString(directory.resolve("site.ae"), "different disk text\n");
    open(new JobClient(channel));
    start(REQUEST);
    answerSolverList(channel.next("ae/job/list"));
    var failed = await(update -> update.state().equals("failed"));
    assertTrue(failed.message().contains("site.ae") && failed.message().contains("disk"));
    ui(() -> {
      assertEquals(failed.message(), currentProblem.message());
      assertFalse(jobs.busy());
      assertTrue(editor.dirty());
      assertEquals("unsaved editor text\n", editor.currentText());
      return null;
    });
    assertEquals("different disk text\n", Files.readString(directory.resolve("site.ae")));
    assertTrue(channel.calls.isEmpty(), "no solver request follows a save failure");
  }

  @Test
  void refusedPaintingFailsTheSolveWithItsReasonAndStartsNothing() throws Exception {
    var why = "The engine refused it. Nothing was painted.";
    open(
        new JobClient(channel),
        new DesignDocuments() {
          @Override
          public boolean hasUnsavedDesignFiles() {
            return true;
          }

          @Override
          public void saveDesignFiles(Consumer<EditorPanel.SaveOutcome> done) {
            done.accept(
                new EditorPanel.SaveOutcome(
                    null,
                    null,
                    new IOException(why),
                    null,
                    EditorPanel.SaveCompletion.NOT_PAINTED,
                    null));
          }

          @Override
          public boolean isBusy() {
            return false;
          }

          @Override
          public boolean fileOperationBlocked() {
            return false;
          }

          @Override
          public long designEditGeneration() {
            return 0;
          }
        });
    start(REQUEST);
    answerSolverList(channel.next("ae/job/list"));
    var failed = await(update -> update.state().equals("failed"));
    assertEquals(why, failed.message());
    assertTrue(channel.calls.isEmpty(), "no solver request follows");
  }

  private void editDesign(String filename, String text) throws Exception {
    var file = Path.of(filename);
    var opened = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      editor.onStateChanged(() -> {
        if (file.equals(editor.currentFile())) opened.countDown();
      });
      editor.open(file);
    });
    assertTrue(opened.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> ExtensionUiFixture.currentEditor(editor).setText(text));
  }

  @Test
  void aBusyEditorWithUnsavedDesignFilesRefusesTheSolveWithoutSavingOrStarting() throws Exception {
    var saves = new AtomicInteger();
    open(
        new JobClient(channel),
        new DesignDocuments() {
          @Override
          public boolean hasUnsavedDesignFiles() {
            return true;
          }

          @Override
          public void saveDesignFiles(Consumer<EditorPanel.SaveOutcome> done) {
            saves.incrementAndGet();
          }

          @Override
          public boolean isBusy() {
            return true;
          }

          @Override
          public boolean fileOperationBlocked() {
            return true;
          }

          @Override
          public long designEditGeneration() {
            return 0;
          }
        });
    start(REQUEST);
    answerSolverList(channel.next("ae/job/list"));
    await(update -> update.state().equals("failed"));
    ui(() -> {
      assertEquals("The editor is still working on the design files.", currentProblem.message());
      assertEquals(0, saves.get());
      assertFalse(jobs.busy());
      return null;
    });
    assertTrue(channel.calls.isEmpty());
  }

  @Test
  void onlyPublishedSolversOfThisModuleCanStartAndPendingJobsExcludeOthers() throws Exception {
    open(new JobClient(channel));
    start(REQUEST);
    ui(() -> {
      assertTrue(jobs.busy());
      assertThrows(IllegalStateException.class, () -> jobs.start(REQUEST));
      return null;
    });
    channel
        .next("ae/job/list")
        .answer(
            Map.of(
                "jobs",
                List.of(
                    Map.of(
                        "component",
                        "someone.else",
                        "name",
                        "profile",
                        "kinds",
                        List.of("deck")))));
    var failed = await(update -> update.state().equals("failed"));
    assertFalse(failed.message().contains(COMPONENT));
    ui(() -> {
      assertFalse(jobs.busy());
      assertTrue(completed.isEmpty());
      return null;
    });
    assertTrue(channel.calls.isEmpty());
  }

  // Plant: looking only at `jobs` tells the builder that the component does not provide what it
  // registered.
  @Test
  void aRequestThatNamesASurveyIsRefusedAsOneAndNeverStarted() throws Exception {
    open(new JobClient(channel));
    start(REQUEST);
    channel
        .next("ae/job/list")
        .answer(
            Map.of(
                "jobs",
                List.of(),
                "surveys",
                List.of(Map.of("component", COMPONENT, "name", "profile", "settings", List.of()))));
    var failed = await(update -> update.state().equals("failed"));
    assertEquals(
        JobPreviews.name(COMPONENT) + " offers profile as a survey, not as a solver.",
        failed.message());
    assertTrue(channel.calls.isEmpty());
  }

  // Plant: matching a survey by its name alone says this component has another one's survey.
  @Test
  void aSurveyOfTheSameNameInAnotherComponentIsNotThisComponents() throws Exception {
    open(new JobClient(channel));
    start(REQUEST);
    channel
        .next("ae/job/list")
        .answer(
            Map.of(
                "jobs",
                List.of(),
                "surveys",
                List.of(
                    Map.of(
                        "component", "other.survey", "name", "profile", "settings", List.of()))));
    var failed = await(update -> update.state().equals("failed"));
    assertEquals(
        JobPreviews.name(COMPONENT) + " doesn’t provide the requested solver.", failed.message());
  }

  private static final List<Map<String, Object>> DECLARED =
      List.of(
          Map.of(
              "name", "width",
              "type", "INTEGER",
              "presence", "required",
              "words", new Object[0],
              "label", "Ridge width",
              "minimum", 1,
              "maximum", 9),
          Map.of("name", "trim", "type", "NAME", "presence", "optional", "words", new Object[0]));

  private static Jobs.SurveyRequest survey(Jobs.SurveyArea area, Map<String, String> settings) {
    return new Jobs.SurveyRequest("ridge", area, settings, "surveyed.ae");
  }

  private void startSurvey(Jobs.SurveyRequest request) throws Exception {
    ui(() -> {
      handle = jobs.startSurvey(request);
      assertEquals("pending", handle.current().state());
      assertEquals("Checking the survey.", handle.current().message());
      handle.follow(updates::add);
      return null;
    });
  }

  private void answerSurveyList() throws Exception {
    answerSurveyList(DECLARED);
  }

  private void answerSurveyList(List<Map<String, Object>> settings) throws Exception {
    var declared =
        settings.stream()
            .map(setting -> {
              var copy = new HashMap<>(setting);
              copy.put("words", null);
              return copy;
            })
            .toList();
    channel
        .next("ae/job/list")
        .answer(
            Map.of(
                "jobs",
                List.of(),
                "surveys",
                List.of(Map.of("component", COMPONENT, "name", "ridge", "settings", declared))));
  }

  private static LanguageServer.Element placed(String name, LanguageServer.Box box) {
    return new LanguageServer.Element(
        name, "deck", COMPONENT, "decks.ae", 0, 0, box, 0, 1, List.of());
  }

  private void openOnSelection(List<String> selected) throws Exception {
    open(language(LanguageServer.State.READY, null, checking));
    ui(() -> {
      jobs.selection(() -> selected);
      return null;
    });
  }

  // Plant: an integer sent as text, or the box of one selected element alone, starts another
  // survey than the module asked for.
  @Test
  void aSurveyOfTheSelectionStartsWithOneBoxAroundItAndItsSettings() throws Exception {
    elements.add(placed("east", new LanguageServer.Box(8, 2, -1, 12, 4, 3)));
    elements.add(placed("west", new LanguageServer.Box(-3, 3, 0, 1, 9, 2)));
    elements.add(placed("other", new LanguageServer.Box(100, 100, 100, 101, 101, 101)));
    openOnSelection(List.of("east", "west"));

    startSurvey(survey(Jobs.SurveyArea.SELECTION, Map.of("width", "3", "trim", "stone")));
    var bounds = new Jobs.Box(new Jobs.Cell(-3, 2, -1), new Jobs.Cell(12, 9, 3));
    ui(() -> {
      assertEquals(Optional.of(bounds), handle.surveyedBox());
      return null;
    });
    answerSurveyList();
    var start = channel.next("ae/job/start");

    assertEquals(
        Map.of(
            "component",
            COMPONENT,
            "survey",
            "ridge",
            "boxes",
            List.of(Map.of("min", List.of(-3L, 2L, -1L), "max", List.of(12L, 9L, 3L))),
            "settings",
            Map.of("width", 3L, "trim", "stone"),
            "path",
            "surveyed.ae"),
        start.params());
    start.answer(Map.of("job", JOB, "directory", ".ae/jobs/" + JOB + "/"));
    channel.next("ae/job/result");
    var running = await(update -> update.state().equals("running"));
    assertEquals("Running Ridge.", running.message());
    ui(() -> {
      assertEquals("Running Ridge", jobs.activeJob());
      assertTrue(jobs.surveying());
      assertTrue(jobs.blocksTools());
      var refused = assertThrows(IllegalStateException.class, () -> jobs.start(REQUEST));
      assertEquals("This extension already has a survey in progress.", refused.getMessage());
      handle.cancel();
      return null;
    });
    channel.next("ae/job/cancel");
  }

  @Test
  void worldSurveyNamesTheOpenAssemblyAndThePhysicalDesign() throws Exception {
    elements.add(placed("bay.east", new LanguageServer.Box(0, 0, 0, 1, 1, 1)));
    openOnSelection(List.of("bay.east"));
    var root = directory.toRealPath();
    Files.delete(root.resolve("site.ae"));
    Files.createDirectory(root.resolve("bay"));
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.writeString(
        root.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [1,2,3] } }");
    Files.createDirectory(root.resolve(".ae-world"));
    Files.writeString(
        root.resolve(".ae-world/format.json"), WorldFormat.newDeclaration("hall", "bay"));
    var point = new WorldInspection.Point(0, 0, 0);
    var world =
        new WorldInspection.World(
            WorldFormat.read(root, "hall", "bay"),
            new WorldInspection.Assembly("bay", "minecraft:overworld", point, point),
            null);
    ui(() -> {
      jobs.world(new WorldModuleFiles(world, COMPONENT));
      return null;
    });
    startSurvey(
        new Jobs.SurveyRequest(
            "ridge", Jobs.SurveyArea.SELECTION, Map.of("width", "3"), "bay/world.ae"));
    answerSurveyList();
    var start = channel.next("ae/job/start");
    assertEquals("bay", start.params().get("assembly"));
    assertEquals("bay/world.ae", start.params().get("path"));
  }

  @Test
  void aSelectionWithoutAPlaceRefusesTheSurveyBeforeAnythingIsAsked() throws Exception {
    elements.add(placed("east", new LanguageServer.Box(0, 0, 0, 1, 1, 1)));
    elements.add(placed("nowhere", null));
    var selected = new ArrayList<String>();
    openOnSelection(selected);
    var request = survey(Jobs.SurveyArea.SELECTION, Map.of("width", "3"));
    ui(() -> {
      var empty = assertThrows(ExtensionCalls.Refusal.class, () -> jobs.startSurvey(request));
      assertEquals("Select what the survey should cover, then run it again.", empty.getMessage());
      selected.add("east");
      selected.add("nowhere");
      var unplaced = assertThrows(ExtensionCalls.Refusal.class, () -> jobs.startSurvey(request));
      assertEquals(
          "Studio can’t tell where nowhere is, so a survey can’t cover the selection. Fetch the world"
              + " first if this site has none.",
          unplaced.getMessage());
      assertEquals(unplaced.getMessage(), currentProblem.message());
      selected.remove("nowhere");
      // The reason to wait, only while there is a check to wait for.
      outdated.set(true);
      checking.set(true);
      var unchecked = assertThrows(ExtensionCalls.Refusal.class, () -> jobs.startSurvey(request));
      assertEquals(
          "Studio can’t tell where the selection is until the design is checked.",
          unchecked.getMessage());
      checking.set(false);
      var stale = assertThrows(ExtensionCalls.Refusal.class, () -> jobs.startSurvey(request));
      assertEquals(
          "Studio can’t tell where the selection is until the design is checked again.",
          stale.getMessage());
      // An error that judges only the finished plan is not why the selection has no place.
      findings.add(planError());
      var planOnly = assertThrows(ExtensionCalls.Refusal.class, () -> jobs.startSurvey(request));
      assertEquals(stale.getMessage(), planOnly.getMessage());
      findings.add(designError());
      var broken = assertThrows(ExtensionCalls.Refusal.class, () -> jobs.startSurvey(request));
      assertEquals(
          "Studio can’t tell where the selection is while the design has errors. Fix them, then run"
              + " the survey again.",
          broken.getMessage());
      assertEquals("view.findings", currentProblem.actionId());
      assertFalse(jobs.busy());
      return null;
    });
    assertTrue(channel.calls.isEmpty());
  }

  // Plant: a survey that reaches the drawing or the engine with a setting the engine refuses.
  @Test
  void aSettingTheSurveyCannotTakeFailsItInWordsBeforeTheBoxIsDrawn() throws Exception {
    open(new JobClient(channel));
    var window = askedBy();
    startSurvey(survey(Jobs.SurveyArea.DRAWN_BOX, Map.of("width", "12")));
    answerSurveyList();

    var failed = await(update -> update.state().equals("failed"));

    assertEquals("Ridge width must be from 1 to 9.", failed.message());
    ui(() -> {
      assertEquals(failed.message(), currentProblem.message());
      assertEquals("Survey: ridge\nExtension: " + COMPONENT, currentProblem.details());
      assertNull(window.drawn);
      assertFalse(jobs.busy());
      return null;
    });
    assertTrue(channel.calls.isEmpty());
  }

  // Plant: drawing tools kept closed while the job waits for a box leave the builder unable to
  // draw it.
  @Test
  void aDrawnSurveyOpensTheToolsForItsBoxThenAsksBeforeItStarts() throws Exception {
    open(new JobClient(channel));
    var window = askedBy();
    startSurvey(survey(Jobs.SurveyArea.DRAWN_BOX, Map.of("width", "3")));
    answerSurveyList();
    var waiting = await(update -> update.message().startsWith("Draw the box"));
    assertEquals("Draw the box for Ridge.", waiting.message());
    var box = new Jobs.Box(new Jobs.Cell(1, 2, 3), new Jobs.Cell(4, 5, 6));
    ui(() -> {
      assertEquals("Ridge box", window.drawingTitle);
      assertFalse(jobs.blocksTools());
      assertTrue(jobs.busy());
      assertEquals("Waiting for you to draw the Ridge box", jobs.activeJob());
      assertEquals(Optional.empty(), handle.surveyedBox());
      window.drawn.accept(box);
      assertTrue(jobs.blocksTools());
      assertEquals(Optional.of(box), handle.surveyedBox());
      assertEquals(
          new ExtensionJobs.Survey("Ridge", box, Map.of("Ridge width", "3"), "surveyed.ae", null),
          window.survey);
      var given = SolveContent.Row.field("Ridge width", "3");
      assertTrue(SolveContent.survey(window.survey).rows().contains(given), "the card says it");
      return null;
    });
    await(update -> update.message().equals("Waiting for you to start the survey."));
    assertTrue(channel.calls.isEmpty());

    ui(() -> {
      window.start.run();
      return null;
    });

    var start = channel.next("ae/job/start");
    assertEquals(
        List.of(Map.of("min", List.of(1L, 2L, 3L), "max", List.of(4L, 5L, 6L))),
        start.params().get("boxes"));
    start.answer(Map.of("job", JOB, "directory", ".ae/jobs/" + JOB + "/"));
    channel.next("ae/job/result");
  }

  // Plant: a drawing closed by the builder leaves the job waiting for good.
  @Test
  void closingTheDrawingCancelsTheSurvey() throws Exception {
    open(new JobClient(channel));
    var window = askedBy();
    startSurvey(survey(Jobs.SurveyArea.DRAWN_BOX, Map.of("width", "3")));
    answerSurveyList();
    await(update -> update.message().startsWith("Draw the box"));

    ui(() -> {
      window.abandoned.run();
      return null;
    });

    var cancelled = await(update -> update.state().equals("cancelled"));
    assertEquals("Survey cancelled.", cancelled.message());
    ui(() -> {
      assertFalse(jobs.busy());
      return null;
    });
    assertTrue(channel.calls.isEmpty());
  }

  // Plant: a survey its module cancels or closes leaves the drawing open over the workspace.
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aSurveyGivenUpWhileItWaitsForItsBoxTakesTheDrawingDown(boolean closed) throws Exception {
    open(new JobClient(channel));
    var window = askedBy();
    startSurvey(survey(Jobs.SurveyArea.DRAWN_BOX, Map.of("width", "3")));
    answerSurveyList();
    await(update -> update.message().startsWith("Draw the box"));

    ui(() -> {
      if (closed) handle.close();
      else handle.cancel();
      assertEquals("cancelled", handle.current().state());
      return null;
    });

    ui(() -> {
      assertEquals(1, window.takenDown);
      assertFalse(jobs.busy());
      // A box that arrives for a survey that is over starts nothing.
      window.drawn.accept(new Jobs.Box(new Jobs.Cell(0, 0, 0), new Jobs.Cell(1, 1, 1)));
      assertNull(window.survey);
      return null;
    });
    assertTrue(channel.calls.isEmpty());
  }

  private static final Jobs.Box DRAWN =
      new Jobs.Box(new Jobs.Cell(1, 2, 3), new Jobs.Cell(4, 5, 6));

  private static LanguageServer.Diagnostic designError() {
    return new LanguageServer.Diagnostic("site.ae", 0, 0, 1, 1, "AE0001", "", "", "A finding.");
  }

  private static LanguageServer.Diagnostic planError() {
    return new LanguageServer.Diagnostic("site.ae", 0, 0, 1, 1, "AE5004", "", "", "A finding.");
  }

  /// A drawn survey whose box has been given, at the question of whether to run it.
  private Asked drawnSurvey() throws Exception {
    var window = askedBy();
    startSurvey(survey(Jobs.SurveyArea.DRAWN_BOX, Map.of("width", "3")));
    answerSurveyList();
    await(update -> update.message().startsWith("Draw the box"));
    ui(() -> {
      window.drawn.accept(DRAWN);
      return null;
    });
    await(update -> update.message().equals("Waiting for you to start the survey."));
    return window;
  }

  private void run(Asked window) throws Exception {
    ui(() -> {
      window.start.run();
      return null;
    });
  }

  private void settleCheck() throws Exception {
    ui(() -> {
      checking.set(false);
      checkListener.get().run();
      return null;
    });
  }

  // Plants: a survey sent over unsaved text, or while a check of what it reads is running.
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aSurveyIsSentOnceItsTextIsSavedAndChecked(boolean unsaved) throws Exception {
    if (unsaved) editDesign("site.ae", "saved before the survey\n");
    open(language(LanguageServer.State.READY, null, checking));
    var window = drawnSurvey();

    checking.set(true);
    run(window);

    await(update -> update.message().equals(EditorPanel.SOLVE_ADMISSION_WAIT));
    if (unsaved)
      assertEquals("saved before the survey\n", Files.readString(directory.resolve("site.ae")));
    ui(() -> {
      assertTrue(jobs.waitingForCheck());
      assertTrue(jobs.surveyWaitingForCheck());
      return null;
    });
    assertTrue(channel.calls.isEmpty(), "no start until the check settles");
    settleCheck();
    channel.next("ae/job/start");
  }

  // Plant: files that change between the save and the end of its check are surveyed all the same.
  @Test
  void aDesignFileThatChangesBeforeTheCheckEndsStopsTheSurvey() throws Exception {
    editDesign("site.ae", "saved before the survey\n");
    open(language(LanguageServer.State.READY, null, checking));
    var window = drawnSurvey();
    checking.set(true);
    run(window);
    await(update -> update.message().equals(EditorPanel.SOLVE_ADMISSION_WAIT));

    versions.set(Map.of("site.ae", 2));
    settleCheck();

    var failed = await(update -> update.state().equals("failed"));
    assertEquals("The design files changed before the survey could start.", failed.message());
    assertTrue(channel.calls.isEmpty());
  }

  // Plant: a module that cancels as it hears the survey start is not heard.
  @Test
  void aCancelHeardAsTheSurveyStartsKeepsItFromTheEngine() throws Exception {
    open(language(LanguageServer.State.READY, null, checking));
    var window = drawnSurvey();
    ui(() -> {
      handle.follow(update -> {
        if (update.message().equals("Starting the survey.")) handle.cancel();
      });
      window.start.run();
      assertEquals("cancelled", handle.current().state());
      assertFalse(jobs.busy());
      return null;
    });
    assertTrue(channel.calls.isEmpty());
  }

  // Plant: a box drawn on an engine that has since been replaced is asked about.
  @Test
  void aBoxDrawnAfterTheEngineRestartedStartsNothing() throws Exception {
    open(language(LanguageServer.State.READY, null, checking));
    var window = askedBy();
    startSurvey(survey(Jobs.SurveyArea.DRAWN_BOX, Map.of("width", "3")));
    answerSurveyList();
    await(update -> update.message().startsWith("Draw the box"));

    ui(() -> {
      generation.incrementAndGet();
      window.drawn.accept(DRAWN);
      assertNull(window.survey);
      assertEquals("failed", handle.current().state());
      return null;
    });
    assertTrue(channel.calls.isEmpty());
  }

  // Plants: the keys that drew the box counted as typing, so that the card does not take them, or a
  // card that offers to run a survey on a stopped engine without saying so.
  @Test
  void theCardReadsTheKeysAndTheEngineAsTheyAreWhenItAsks() throws Exception {
    open(language(LanguageServer.State.READY, null, checking));
    var window = askedBy();
    startSurvey(survey(Jobs.SurveyArea.DRAWN_BOX, Map.of("width", "3")));
    answerSurveyList();
    await(update -> update.message().startsWith("Draw the box"));

    ui(() -> {
      window.keys++;
      window.drawn.accept(DRAWN);
      assertFalse(window.typedSinceAsked.getAsBoolean());
      assertNull(SolveContent.survey(window.read.get()).unavailable());
      nowIn.set(LanguageServer.State.STOPPED);
      assertEquals(
          EngineReadiness.NOT_RUNNING, SolveContent.survey(window.read.get()).unavailable());
      return null;
    });
  }

  // Plant: the settings kept by their label, so that one of two with the same label is run unseen.
  @Test
  void settingsThatShareALabelAreToldApartByTheirNames() throws Exception {
    var shared =
        Stream.of("inner_width", "outer_width")
            .map(name ->
                Map.<String, Object>of(
                    "name", name, "type", "INTEGER", "presence", "optional", "label", "Width"))
            .toList();
    open(new JobClient(channel));
    var window = askedBy();
    startSurvey(survey(Jobs.SurveyArea.DRAWN_BOX, Map.of("inner_width", "3", "outer_width", "7")));
    answerSurveyList(shared);
    await(update -> update.message().startsWith("Draw the box"));

    ui(() -> {
      window.drawn.accept(DRAWN);
      var rows = SolveContent.survey(window.survey).rows();
      assertTrue(rows.contains(SolveContent.Row.field("Width (inner_width)", "3")), "" + rows);
      assertTrue(rows.contains(SolveContent.Row.field("Width (outer_width)", "7")), "" + rows);
      return null;
    });
  }

  // Plants: the engine's one answer for an edit and for a design that never bound read as an edit
  // alone, so that the builder is sent round with nothing to change, or read as errors after an
  // edit.
  @ParameterizedTest
  @CsvSource({
    "true, true, false",
    "false, true, false",
    "true, false, false",
    "false, false, false",
    "true, true, true",
    "false, true, true"
  })
  void aContentModifiedAnswerIsAboutErrorsOnlyWithNoEditSinceTheJobWasAskedFor(
      boolean survey, boolean errors, boolean edited) throws Exception {
    if (errors) findings.add(designError());
    open(language(LanguageServer.State.READY, null, checking));
    if (survey) startSurvey(survey(Jobs.SurveyArea.DRAWN_BOX, Map.of("width", "3")));
    else
      start(new Jobs.Request("profile", Map.of("path", "pad.ae", "line", "0", "character", "0")));
    var list = channel.next("ae/job/list");
    if (edited) sourceRevision.incrementAndGet();
    list.future()
        .completeExceptionally(
            new org.assemblyengine.studio.lsp.ServeRefusal(-32801, "Content modified", Map.of()));

    var failed = await(update -> update.state().equals("failed"));
    var noun = survey ? "survey" : "solve";
    boolean aboutErrors = errors && !edited;
    assertEquals(
        aboutErrors
            ? "The design has errors. Fix them, then run the " + noun + " again."
            : "The design changed before the " + noun + " could start.",
        failed.message());
    ui(() -> {
      assertEquals(aboutErrors ? "view.findings" : null, currentProblem.actionId());
      return null;
    });
  }

  // Plant: an error that refuses no start blamed for the engine's answer.
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aContentModifiedAnswerBesideOnlyAPlanFindingIsNotAboutIt(boolean survey) throws Exception {
    findings.add(planError());
    open(language(LanguageServer.State.READY, null, checking));
    if (survey) startSurvey(survey(Jobs.SurveyArea.DRAWN_BOX, Map.of("width", "3")));
    else
      start(new Jobs.Request("profile", Map.of("path", "pad.ae", "line", "0", "character", "0")));
    channel
        .next("ae/job/list")
        .future()
        .completeExceptionally(
            new org.assemblyengine.studio.lsp.ServeRefusal(-32801, "Content modified", Map.of()));

    var failed = await(update -> update.state().equals("failed"));
    var noun = survey ? "survey" : "solve";
    assertEquals("The design changed before the " + noun + " could start.", failed.message());
  }

  // Plant: a survey that ends without a proposal is offered and recorded as a solve's report.
  @ParameterizedTest
  @ValueSource(strings = {"stopped", "failed", "done"})
  void whatASurveyEndsWithIsCalledASurveys(String outcome) throws Exception {
    elements.add(placed("east", new LanguageServer.Box(0, 0, 0, 1, 1, 1)));
    openOnSelection(List.of("east"));
    startSurvey(survey(Jobs.SurveyArea.SELECTION, Map.of("width", "3")));
    answerSurveyList();
    channel.next("ae/job/start").answer(Map.of("job", JOB, "directory", ".ae/jobs/" + JOB + "/"));
    var reply = result(outcome, null);
    if (outcome.equals("done")) reply.put("refused", Map.of("reason", "content_modified"));

    channel.next("ae/job/result").answer(reply);

    await(update -> update.state().equals(outcome));
    ui(() -> {
      var run = runs.selected();
      assertEquals("Survey job " + JOB.substring(0, 12), run.title());
      assertEquals(
          switch (outcome) {
            case "stopped" -> "The survey stopped before producing a result.";
            case "failed" -> "The survey failed before producing a result.";
            default ->
                "The element’s file has changed since the job started. Run the survey again.";
          },
          run.lines().getLast().text());
      var row = ExtensionWorkspace.noticeRow("notice", currentProblem, () -> {});
      var button = (AbstractButton) ExtensionUiFixture.named(row, "noticeAction");
      assertEquals("Open survey report", button.getText());
      return null;
    });
  }

  // Plant: a stopped survey offers no way to see where, names a place wrongly or shows another.
  @Test
  void aStoppedSurveyOffersEachPlaceFromItsNoticeAndKeepsThemWithItsRun() throws Exception {
    elements.add(placed("east", new LanguageServer.Box(0, 0, 0, 1, 1, 1)));
    openOnSelection(List.of("east"));
    var window = askedBy();
    startSurvey(survey(Jobs.SurveyArea.SELECTION, Map.of("width", "3")));
    answerSurveyList();
    await(update -> update.message().equals("Waiting for you to start the survey."));
    ui(() -> {
      window.start.run();
      return null;
    });
    channel.next("ae/job/start").answer(Map.of("job", JOB, "directory", ".ae/jobs/" + JOB + "/"));
    var reply = result("stopped", null);
    reply.put(
        "report",
        Map.of(
            "summary",
            "Nothing fits.",
            "stops",
            List.of(
                stop("No room under the deck.", List.of(4, 5, 6), List.of(4, 5, 6)),
                stop("", List.of(7, 5, 6), List.of(9, 8, 6)))));
    channel.next("ae/job/result").answer(reply);

    await(update -> update.state().equals("stopped"));
    ui(() -> {
      var stops = runs.selected().stops();
      assertEquals(2, stops.size());
      assertEquals(
          List.of("No room under the deck.", "Cells 7, 5, 6 to 9, 8, 6"),
          currentProblem.places().stream().map(Notice.Place::label).toList());
      var row = ExtensionWorkspace.noticeRow("notice", currentProblem, () -> {});
      assertEquals(
          List.of("No room under the deck.", "Cells 7, 5, 6 to 9, 8, 6"),
          named(row, "stopReason").stream().map(found -> ((JTextArea) found).getText()).toList());
      var buttons = named(row, "stopShow");
      assertEquals(2, buttons.size());
      ((AbstractButton) buttons.getLast()).doClick(0);
      ((AbstractButton) buttons.getFirst()).doClick(0);
      assertEquals(List.of(stops.getLast(), stops.getFirst()), window.shownStops);

      // The headline doesn't say why, so one place has its reason beside its button too.
      var one =
          new Notice(
              "The survey stopped.",
              null,
              null,
              null,
              true,
              null,
              currentProblem.places().subList(0, 1));
      var single = ExtensionWorkspace.noticeRow("notice", one, null);
      assertEquals(
          List.of("No room under the deck."),
          named(single, "stopReason").stream()
              .map(found -> ((JTextArea) found).getText())
              .toList());
      var show = (AbstractButton) named(single, "stopShow").getFirst();
      assertEquals("Show", show.getText());
      assertEquals(
          "No room under the deck.", show.getAccessibleContext().getAccessibleDescription());
      return null;
    });
  }

  private static Map<String, Object> stop(String reason, List<Integer> min, List<Integer> max) {
    return Map.of("reason", reason, "box", Map.of("min", min, "max", max));
  }

  private static List<Component> named(Component root, String name) {
    var found = new ArrayList<Component>();
    if (name.equals(root.getName())) found.add(root);
    if (root instanceof Container container)
      for (var child : container.getComponents()) found.addAll(named(child, name));
    return found;
  }

  @Test
  void aDrawingThatCannotOpenFailsTheSurveyWithWhy() throws Exception {
    open(new JobClient(channel));
    startSurvey(survey(Jobs.SurveyArea.DRAWN_BOX, Map.of("width", "3")));
    answerSurveyList();

    var failed = await(update -> update.state().equals("failed"));

    assertEquals("Studio has nowhere to draw a box.", failed.message());
    assertTrue(channel.calls.isEmpty());
  }

  // Plant: a solver of that name run as a survey, or reported as missing.
  @Test
  void aSolverIsNotStartedAsASurvey() throws Exception {
    open(new JobClient(channel));
    startSurvey(
        new Jobs.SurveyRequest("profile", Jobs.SurveyArea.DRAWN_BOX, Map.of(), "surveyed.ae"));
    answerSolverList(channel.next("ae/job/list"));

    var failed = await(update -> update.state().equals("failed"));

    assertEquals(
        JobPreviews.name(COMPONENT) + " offers profile as a solver, not as a survey.",
        failed.message());
    assertTrue(channel.calls.isEmpty());
  }

  @Test
  void aRefusedPathForNewElementsIsNamed() throws Exception {
    elements.add(placed("east", new LanguageServer.Box(0, 0, 0, 1, 1, 1)));
    openOnSelection(List.of("east"));
    startSurvey(survey(Jobs.SurveyArea.SELECTION, Map.of("width", "3")));
    answerSurveyList();

    channel
        .next("ae/job/start")
        .future()
        .completeExceptionally(
            ServeError.of(-32602, "Invalid path", Map.of("path", "surveyed.ae")));

    var failed = await(update -> update.state().equals("failed"));
    assertEquals("The engine can’t put new elements in surveyed.ae.", failed.message());
  }

  @Test
  void progressRoutesOnlyOwnedIdsAndFollowRegistrationsUnsubscribeIndependently() throws Exception {
    open(new JobClient(channel));
    start(REQUEST);
    var result = running();
    var observed = new ArrayList<Jobs.Update>();
    var registrations = new Registration[2];
    ui(() -> {
      Consumer<Jobs.Update> listener = observed::add;
      registrations[0] = handle.follow(listener);
      registrations[1] = handle.follow(listener);
      registrations[0].close();
      registrations[0].close();
      return null;
    });
    channel.progress("0".repeat(64), 2, 10L);
    channel.progress(JOB, 4, 10L);
    var progress = await(update -> update.progress() == 0.4);
    assertEquals(0.4, progress.progress());
    ui(() -> {
      assertEquals(List.of(progress), observed);
      registrations[1].close();
      return null;
    });
    channel.progress(JOB, 10, null);
    assertEquals(-1, await(update -> update.message().contains("10 complete")).progress());
    result.answer(result("done", edit()));
    await(update -> update.state().equals("done"));
    ui(() -> {
      assertEquals(List.of(progress), observed);
      return null;
    });
    assertTrue(channel.listeners.isEmpty());
  }

  // Plant: a start that reaches the engine while the builder is still being asked.
  @Test
  void aSolveWaitsForTheBuilderBeforeAnythingIsAskedOfTheEngine() throws Exception {
    open(new JobClient(channel));
    var window = askedBy();
    start(REQUEST);
    answerSolverList(channel.next("ae/job/list"));
    await(update -> update.message().equals("Waiting for you to start the solve."));
    ui(() -> {
      assertEquals(new ExtensionJobs.Solve(null, COMPONENT, "profile", null), window.asked);
      assertTrue(jobs.busy());
      assertEquals("Waiting for you to start the solve", jobs.activeJob());
      assertTrue(channel.calls.isEmpty());
      window.start.run();
      return null;
    });
    channel.next("ae/job/start");
  }

  // Plant: a cancelled question leaves the job in progress, or its preview on show.
  @Test
  void aSolveCancelledWhileItWaitsNeverStartsAndTakesTheQuestionDown() throws Exception {
    open(new JobClient(channel));
    var window = askedBy();
    start(REQUEST);
    answerSolverList(channel.next("ae/job/list"));
    await(update -> update.message().equals("Waiting for you to start the solve."));
    ui(() -> {
      window.cancel.run();
      assertEquals("cancelled", handle.current().state());
      assertFalse(jobs.busy());
      assertEquals(1, window.dismissed);
      return null;
    });
    assertTrue(channel.calls.isEmpty());

    start(REQUEST);
    answerSolverList(channel.next("ae/job/list"));
    await(update -> update.message().equals("Waiting for you to start the solve."));
    ui(() -> {
      jobs.close();
      assertEquals(2, window.dismissed);
      return null;
    });
    assertTrue(channel.calls.isEmpty());
  }

  // Plant: a second preview opened over the first, so one of the two is never answered.
  @Test
  void anotherSolveThatWaitsRefusesThisOneAndARefusedOutOfDateSolveSaysWhy() throws Exception {
    open(new JobClient(channel));
    var window = askedBy();
    window.waiting = true;
    ui(() -> {
      var refusal = assertThrows(ExtensionCalls.Refusal.class, () -> jobs.start(REQUEST));
      assertEquals(refusal.getMessage(), currentProblem.message());
      assertFalse(jobs.busy());
      assertEquals(1, window.keysTaken, "the waiting card gets the keys");
      window.refusal = "The engine is not ready.";
      refusal = assertThrows(ExtensionCalls.Refusal.class, jobs::solveOutOfDate);
      assertEquals("The engine is not ready.", refusal.getMessage());
      assertEquals("The engine is not ready.", currentProblem.message());
      assertEquals(2, window.keysTaken);
      window.refusal = null;
      jobs.solveOutOfDate();
      assertNull(currentProblem);
      jobs.close();
      assertThrows(IllegalStateException.class, jobs::solveOutOfDate);
      assertEquals(2, window.outOfDate);
      return null;
    });
    assertTrue(channel.calls.isEmpty());
  }

  // Plants: a stop or a confirmation thrown away when the solve is asked for, so that cancelling
  // the question loses them although nothing ran.
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void theLastStopStandsUntilASolveGoesAhead(boolean skipped) throws Exception {
    var target = new LanguageServer.ElementKey("decks.ae", 0, 0, "de".repeat(32));
    open(language(LanguageServer.State.READY, target, false));
    var window = askedBy();
    var request = Jobs.Request.forElement("profile", "crossing");
    startAndAnswer(request, window);
    var reply = result("stopped", null);
    reply.put(
        "report",
        Map.of(
            "summary",
            "No room.",
            "stops",
            List.of(
                Map.of(
                    "reason",
                    "No room",
                    "box",
                    Map.of("min", List.of(0, 0, 0), "max", List.of(1, 1, 1))))));
    var first = channel.next("ae/job/start");
    first.answer(Map.of("job", JOB, "directory", ".ae/jobs/" + JOB + "/"));
    channel.next("ae/job/result").answer(reply);
    await(update -> update.state().equals("stopped"));

    start(request);
    answerSolverList(channel.next("ae/job/list"));
    await(update -> update.message().equals("Waiting for you to start the solve."));
    ui(() -> {
      assertTrue(jobs.latestStop("crossing").isPresent(), "asked for, nothing has run");
      window.cancel.run();
      assertTrue(jobs.latestStop("crossing").isPresent(), "cancelled, nothing has run");
      assertEquals(1, window.starting);
      window.skip = skipped;
      return null;
    });

    startAndAnswer(request, window);
    var start = channel.next("ae/job/start");
    ui(() -> {
      assertTrue(jobs.latestStop("crossing").isPresent(), "the engine has not taken the solve");
      assertEquals(1, window.starting);
      return null;
    });
    start.answer(Map.of("job", JOB, "directory", ".ae/jobs/" + JOB + "/"));
    channel.next("ae/job/result");
    await(update -> update.state().equals("running"));
    ui(() -> {
      assertTrue(jobs.latestStop("crossing").isEmpty());
      assertEquals(2, window.starting);
      return null;
    });
  }

  // Plant: the stops of a solve that told the engine of an outside save as it started are taken
  // for stops of the design before that save.
  @Test
  void theStopsOfASolveThatReportedAnOutsideSaveAsItStartedAreCurrent() throws Exception {
    var target = new LanguageServer.ElementKey("decks.ae", 0, 0, "de".repeat(32));
    open(language(LanguageServer.State.READY, target, false));
    savedOutside.add("other.ae");
    var window = askedBy();
    startAndAnswer(Jobs.Request.forElement("profile", "crossing"), window);
    var reply = result("stopped", null);
    reply.put(
        "report",
        Map.of(
            "summary",
            "No room.",
            "stops",
            List.of(
                Map.of(
                    "reason",
                    "No room",
                    "box",
                    Map.of("min", List.of(0, 0, 0), "max", List.of(1, 1, 1))))));
    channel.next("ae/job/start").answer(Map.of("job", JOB, "directory", ".ae/jobs/" + JOB + "/"));
    channel.next("ae/job/result").answer(reply);
    await(update -> update.state().equals("stopped"));

    ui(() -> {
      assertEquals(ExtensionJobs.StopAge.CURRENT, jobs.latestStop("crossing").orElseThrow());
      return null;
    });
  }

  // Plant: a second solve that reached the preview while the solvers were listed is asked anyway,
  // which the preview refuses with an error.
  @Test
  void aSolveThatStartsToWaitWhileTheSolversAreListedRefusesThisOne() throws Exception {
    open(new JobClient(channel));
    var window = askedBy();
    start(REQUEST);
    var list = channel.next("ae/job/list");
    ui(() -> window.waiting = true);
    answerSolverList(list);
    var failed = await(update -> update.state().equals("failed"));
    assertEquals(ExtensionJobs.SOLVE_WAITING, failed.message());
    ui(() -> {
      assertEquals(ExtensionJobs.SOLVE_WAITING, currentProblem.message());
      assertEquals(1, window.keysTaken, "the waiting card gets the keys");
      assertNull(window.asked);
      assertFalse(jobs.busy());
      return null;
    });
    assertTrue(channel.calls.isEmpty());
  }

  // Plants: an element named when the preview opened and never read again, so that Enter solves
  // another one than the card shows; and a name read while a design check is still to move it.
  @Test
  void aSolveByPositionIsReadAgainAgainstTheDesignAsItIsNow() throws Exception {
    var checking = new AtomicBoolean();
    elements.add(element("first", 0, 4));
    open(language(LanguageServer.State.READY, null, checking));
    var window = askedBy();
    start(REQUEST);
    answerSolverList(channel.next("ae/job/list"));
    await(update -> update.message().equals("Waiting for you to start the solve."));
    ui(() -> {
      assertEquals("first", window.asked.element());
      elements.set(0, element("second", 0, 4));
      elements.add(element("first", 6, 10));
      assertEquals("second", window.reread.get().element());
      assertNull(window.reread.get().unavailable());
      checking.set(true);
      assertEquals(EditorPanel.SOLVE_ADMISSION_WAIT, window.reread.get().unavailable());
      checking.set(false);
      outdated.set(true);
      assertNotNull(window.reread.get().unavailable(), "no check is coming to name the element");
      var named = List.copyOf(elements);
      elements.clear();
      assertNull(window.reread.get().unavailable(), "with no name on show nothing is claimed");
      elements.addAll(named);
      outdated.set(false);
      window.start.run();
      assertEquals("Solving second", jobs.activeJob());
      return null;
    });
    channel.next("ae/job/start");
  }

  // Plant: a refusal takes the place of the running solve's notice, and its Stop goes with it.
  @Test
  void aRefusedOutOfDateSolveLeavesARunningSolveItsNotice() throws Exception {
    open(new JobClient(channel));
    var window = askedBy();
    start(REQUEST);
    answerSolverList(channel.next("ae/job/list"));
    await(update -> update.message().equals("Waiting for you to start the solve."));
    ui(() -> {
      window.start.run();
      return null;
    });
    channel.next("ae/job/start").answer(Map.of("job", JOB, "directory", ".ae/jobs/" + JOB + "/"));
    channel.next("ae/job/result");
    await(update -> update.state().equals("running"));
    var running = ui(() -> currentProblem);
    assertEquals("tools.cancel-job", running.actionId());
    ui(() -> {
      window.refusal = "The engine is not ready.";
      assertThrows(ExtensionCalls.Refusal.class, jobs::solveOutOfDate);
      assertEquals(running, currentProblem);
      assertEquals("The engine is not ready.", notices.getLast());
      return null;
    });
  }

  // Plant: Stop pressed before the start is answered, and then refused, leaves the last stop and
  // the last accepted solve standing beside a solve that runs.
  @Test
  void aStopThatFailsAfterALateStartSaysTheSolveWentAhead() throws Exception {
    var window = stoppedOnceAndAskedAgain();
    var start = channel.next("ae/job/start");
    ui(() -> {
      handle.cancel();
      return null;
    });
    start.answer(Map.of("job", JOB, "directory", ".ae/jobs/" + JOB + "/"));
    var cancel = channel.next("ae/job/cancel");
    ui(() -> {
      assertEquals(1, window.starting, "it may yet be stopped before anything runs");
      assertTrue(jobs.latestStop("crossing").isPresent());
      return null;
    });
    cancel.future().completeExceptionally(new IOException("Cancel disconnected"));
    await(update -> update.message().contains("couldn’t stop"));
    ui(() -> {
      assertEquals(2, window.starting);
      assertTrue(jobs.latestStop("crossing").isEmpty());
      return null;
    });
    channel.next("ae/job/result");
    ui(() -> {
      handle.cancel();
      return null;
    });
    channel
        .next("ae/job/cancel")
        .future()
        .completeExceptionally(new IOException("Cancel disconnected again"));
    await(update -> update.message().contains("couldn’t stop"));
    ui(() -> {
      assertEquals(2, window.starting, "said once for each solve");
      return null;
    });
  }

  // Plant: a connection that drops after the start was sent leaves the last accepted solve and its
  // Undo on show beside a solve that may be running.
  @Test
  void aConnectionLostAfterTheStartWasSentSaysTheSolveWentAhead() throws Exception {
    var window = stoppedOnceAndAskedAgain();
    channel.next("ae/job/start");
    ui(() -> {
      assertEquals(1, window.starting);
      generation.incrementAndGet();
      jobs.connectionChanged();
      assertFalse(jobs.busy());
      assertEquals(2, window.starting);
      return null;
    });
  }

  // Plant: a start whose reply is lost is treated as one that never ran.
  @Test
  void aLostStartReplySaysTheSolveWentAheadOnce() throws Exception {
    var window = stoppedOnceAndAskedAgain();
    channel
        .next("ae/job/start")
        .future()
        .completeExceptionally(new IOException("Reply disconnected"));
    await(update -> update.message().contains("may still be running"));
    ui(() -> {
      assertEquals(2, window.starting);
      assertTrue(jobs.latestStop("crossing").isEmpty());
      generation.incrementAndGet();
      jobs.connectionChanged();
      assertEquals(2, window.starting, "said once for each solve");
      return null;
    });
  }

  /// Solves `crossing` into a stop, asks for it again and starts it, so that the start is on its
  /// way to the engine with the stop still standing.
  private Asked stoppedOnceAndAskedAgain() throws Exception {
    var target = new LanguageServer.ElementKey("decks.ae", 0, 0, "de".repeat(32));
    open(language(LanguageServer.State.READY, target, false));
    var window = askedBy();
    var request = Jobs.Request.forElement("profile", "crossing");
    startAndAnswer(request, window);
    var reply = result("stopped", null);
    reply.put(
        "report",
        Map.of(
            "summary",
            "No room.",
            "stops",
            List.of(
                Map.of(
                    "reason",
                    "No room",
                    "box",
                    Map.of("min", List.of(0, 0, 0), "max", List.of(1, 1, 1))))));
    channel.next("ae/job/start").answer(Map.of("job", JOB, "directory", ".ae/jobs/" + JOB + "/"));
    channel.next("ae/job/result").answer(reply);
    await(update -> update.state().equals("stopped"));
    updates.clear();
    startAndAnswer(request, window);
    return window;
  }

  // Plant: a position outside every block is named after one, so that the card shows an element the
  // engine will not solve.
  @Test
  void aPositionNamesAnElementOnlyInsideItsBlock() throws Exception {
    open(language(LanguageServer.State.READY, null, false));
    var window = askedBy();
    start(new Jobs.Request("profile", Map.of("path", "decks.ae", "line", "2", "character", "5")));
    answerSolverList(channel.next("ae/job/list"));
    await(update -> update.message().equals("Waiting for you to start the solve."));
    ui(() -> {
      record Block(int first, int firstCharacter, int last, int endCharacter, boolean holds) {}
      for (var block :
          List.of(
              new Block(2, 4, 4, 0, true),
              new Block(2, 6, 4, 0, false),
              new Block(0, 9, 4, 0, true),
              new Block(0, 0, 2, 6, true),
              new Block(0, 0, 2, 5, false),
              new Block(3, 0, 4, 0, false),
              new Block(0, 0, 1, 9, false))) {
        elements.clear();
        elements.add(
            new LanguageServer.Element(
                "deck",
                "deck",
                COMPONENT,
                "decks.ae",
                block.first(),
                block.last(),
                null,
                block.firstCharacter(),
                block.endCharacter(),
                List.of()));
        assertEquals(
            block.holds() ? "deck" : null, window.reread.get().element(), block.toString());
      }
      return null;
    });
  }

  private static LanguageServer.Element element(String name, int first, int last) {
    return new LanguageServer.Element(
        name, "deck", COMPONENT, "decks.ae", first, last, null, 0, 1, List.of());
  }

  private void startAndAnswer(Jobs.Request request, Asked window) throws Exception {
    start(request);
    answerSolverList(channel.next("ae/job/list"));
    if (window.skip) return;
    await(update -> update.message().equals("Waiting for you to start the solve."));
    ui(() -> {
      window.start.run();
      return null;
    });
  }

  private void open(LanguageServer language) throws Exception {
    ui(() -> {
      jobs =
          new ExtensionJobs(
              COMPONENT,
              language,
              editor,
              runs,
              previews,
              notices::add,
              this::problem,
              completed::add,
              () -> {});
      return null;
    });
  }

  private Asked askedBy() throws Exception {
    var window = new Asked();
    ui(() -> {
      jobs.window(window);
      return null;
    });
    return window;
  }

  /// A window that asks the builder and keeps the answers for the test to give.
  private static final class Asked implements ExtensionJobs.Window {
    boolean waiting;
    String refusal;
    boolean skip;
    ExtensionJobs.Solve asked;
    Supplier<ExtensionJobs.Solve> reread;
    int starting;
    int keysTaken;
    Runnable start;
    Runnable cancel;
    int dismissed;
    int outOfDate;
    String drawingTitle;
    Consumer<Jobs.Box> drawn;
    Runnable abandoned;
    ExtensionJobs.Survey survey;
    final List<JobClient.Stop> shownStops = new ArrayList<>();
    Supplier<ExtensionJobs.Survey> read;
    BooleanSupplier typedSinceAsked;
    int keys;
    int takenDown;

    @Override
    public void showStop(JobClient.Stop stop) {
      shownStops.add(stop);
    }

    @Override
    public Runnable askSurvey(
        Supplier<ExtensionJobs.Survey> read,
        Runnable start,
        Runnable cancel,
        BooleanSupplier typed) {
      this.read = read;
      survey = read.get();
      typedSinceAsked = typed;
      this.start = start;
      this.cancel = cancel;
      return () -> dismissed++;
    }

    @Override
    public Runnable drawBox(String title, Consumer<Jobs.Box> drawn, Runnable abandoned) {
      drawingTitle = title;
      this.drawn = drawn;
      this.abandoned = abandoned;
      return () -> takenDown++;
    }

    @Override
    public boolean waiting() {
      return waiting;
    }

    @Override
    public BooleanSupplier typing() {
      int since = keys;
      return () -> keys != since;
    }

    @Override
    public Runnable ask(
        Supplier<ExtensionJobs.Solve> solve,
        Runnable start,
        Runnable cancel,
        BooleanSupplier typed) {
      if (skip) return null;
      asked = solve.get();
      reread = solve;
      this.start = start;
      this.cancel = cancel;
      return () -> dismissed++;
    }

    @Override
    public void takeKeys(BooleanSupplier typed) {
      keysTaken++;
    }

    @Override
    public void starting() {
      starting++;
    }

    @Override
    public Optional<String> solveOutOfDate() {
      outOfDate++;
      return Optional.ofNullable(refusal);
    }
  }

  @Test
  void cancelBeforePublishedListReturnsNeverStartsWorker() throws Exception {
    open(new JobClient(channel));
    start(REQUEST);
    var list = channel.next("ae/job/list");
    ui(() -> {
      jobs.cancelRunning();
      assertTrue(jobs.busy());
      return null;
    });
    list.answer(Map.of("jobs", List.of()));
    await(update -> update.state().equals("cancelled"));
    ui(() -> {
      assertFalse(jobs.busy());
      return null;
    });
    assertTrue(channel.calls.isEmpty());
  }

  @Test
  void cancellationWhileStartIsPendingCancelsLateStartedIdAndWaitsForAcknowledgement()
      throws Exception {
    open(new JobClient(channel));
    start(REQUEST);
    var start = listed();
    ui(() -> {
      handle.cancel();
      handle.cancel();
      return null;
    });
    start.answer(Map.of("job", JOB, "directory", ".ae/jobs/" + JOB + "/"));
    var cancel = channel.next("ae/job/cancel");
    assertEquals(Map.of("job", JOB), cancel.params());
    ui(() -> {
      assertTrue(jobs.busy());
      return null;
    });
    cancel.answer(null);
    channel.next("ae/job/result").answer(result("cancelled", null));
    var terminal = await(update -> update.state().equals("cancelled"));
    assertEquals("Solver report.", terminal.report().orElseThrow().summary());
    ui(() -> {
      assertFalse(jobs.busy());
      assertTrue(completed.isEmpty());
      return null;
    });
    assertTrue(channel.calls.isEmpty());
  }

  @Test
  void cancellationDoesNotOpenALateEditOrHideItsActualEngineReport() throws Exception {
    open(new JobClient(channel));
    start(REQUEST);
    var result = running();
    channel.progress("0".repeat(64), 1, 2L);
    ui(() -> {
      jobs.cancelRunning();
      return null;
    });
    var cancel = channel.next("ae/job/cancel");
    assertEquals(Map.of("job", JOB), cancel.params());
    cancel.answer(null);
    result.answer(result("done", edit()));
    var terminal = await(update -> update.report().isPresent());
    ui(() -> {
      assertFalse(jobs.busy());
      assertEquals("done", terminal.state());
      assertEquals(terminal, handle.current());
      assertTrue(completed.isEmpty());
      return null;
    });
    assertTrue(channel.listeners.isEmpty());
    assertTrue(channel.calls.isEmpty());
  }

  @Test
  void closingDuringStartCancelsLateReplyAndDropsEveryCallback() throws Exception {
    open(new JobClient(channel));
    start(REQUEST);
    var start = listed();
    int[] callbackCount = new int[1];
    ui(() -> {
      jobs.close();
      jobs.close();
      callbackCount[0] = callbackThreads.size();
      assertFalse(jobs.busy());
      assertThrows(IllegalStateException.class, () -> handle.follow(update -> {}));
      return null;
    });
    start.answer(Map.of("job", JOB, "directory", ".ae/jobs/" + JOB + "/"));
    channel.next("ae/job/cancel").answer(null);
    ui(() -> {
      assertEquals(callbackCount[0], callbackThreads.size());
      assertTrue(completed.isEmpty());
      assertTrue(notices.isEmpty());
      return null;
    });
    assertTrue(channel.listeners.isEmpty());
    assertTrue(channel.calls.isEmpty());
  }

  @Test
  void handleCloseDropsQueuedProgressAndListenersButStillCancelsItsWorker() throws Exception {
    open(new JobClient(channel));
    start(REQUEST);
    var result = running();
    ui(() -> {
      channel.progress(JOB, 1, 2L);
      handle.close();
      handle.close();
      return null;
    });
    channel.next("ae/job/cancel").answer(null);
    awaitIdle();
    result.answer(result("done", edit()));
    ui(() -> {
      assertTrue(updates.isEmpty());
      assertTrue(completed.isEmpty());
      assertTrue(notices.isEmpty());
      return null;
    });
    assertTrue(channel.listeners.isEmpty());
  }

  @Test
  void failedAndRefusedResultsKeepSolverReportsReasonsAndStops() throws Exception {
    open(new JobClient(channel));
    for (var outcome : List.of("failed", "stopped", "cancelled", "done")) {
      start(REQUEST);
      var result = running();
      var reply = result(outcome, null);
      reply.put(
          "report",
          Map.of(
              "summary",
              "Could not fit the span.",
              "stops",
              List.of(
                  Map.of(
                      "reason",
                      "No room",
                      "box",
                      Map.of("min", List.of(0, 0, 0), "max", List.of(1, 1, 1))))));
      if (outcome.equals("done")) reply.put("refused", Map.of("reason", "content_modified"));
      result.answer(reply);
      var terminal = await(update -> update.state().equals(outcome));
      var box = new Jobs.Box(new Jobs.Cell(0, 0, 0), new Jobs.Cell(1, 1, 1));
      assertEquals(
          new Jobs.Report("Could not fit the span.", List.of(new Jobs.Stop("No room", box))),
          terminal.report().orElseThrow());
      assertFalse(terminal.message().contains("Could not fit the span."));
      assertFalse(terminal.message().contains("No room"));
      ui(() -> {
        assertFalse(jobs.busy());
        assertEquals(terminal, handle.current());
        var run = runs.selected();
        assertFalse(run.recorded());
        assertEquals("Could not fit the span.", run.lines().getFirst().text());
        assertEquals("No room (cells 0, 0, 0 to 1, 1, 1)", run.lines().get(1).text());
        assertEquals(
            switch (outcome) {
              case "done" -> RunLog.State.FINISHED;
              case "cancelled" -> RunLog.State.CANCELLED;
              default -> RunLog.State.FAILED;
            },
            run.state());
        assertTrue(completed.isEmpty());
        return null;
      });
    }
  }

  /// Keep the engine detail in the structured result, not in the status bar.
  @Test
  void aFailedStoreReadKeepsTheEnginesFindingInTheReport() throws Exception {
    open(new JobClient(channel));
    start(REQUEST);
    var result = running();
    var finding = "java.lang.IllegalArgumentException: invalid solver store";
    var reply = result("failed", null);
    reply.put("report", Map.of("summary", finding, "stops", List.of()));
    result.answer(reply);

    var failed = await(update -> update.state().equals("failed"));

    assertFalse(failed.message().contains(finding));
    assertEquals(finding, failed.report().orElseThrow().summary());
    assertEquals("view.runs", ui(() -> currentProblem.actionId()));
    assertTrue(ui(() -> currentProblem.details()).contains(finding));
  }

  /// A solver may repeat its only stop's reason in the summary. Runs should show the reason once,
  /// with the affected cells, and keep it out of the short status.
  @Test
  void aStopRepeatedAsTheSummaryIsSaidOnce() throws Exception {
    open(new JobClient(channel));
    start(REQUEST);
    var result = running();
    var reason = "STRUCTURE: built or unknown block minecraft:bedrock";
    var reply = result("stopped", null);
    reply.put(
        "report",
        Map.of(
            "summary",
            reason,
            "stops",
            List.of(
                Map.of(
                    "reason",
                    reason,
                    "box",
                    Map.of("min", List.of(11, -64, 11), "max", List.of(11, -64, 11))))));
    result.answer(reply);
    var terminal = await(update -> update.state().equals("stopped"));
    assertFalse(terminal.message().contains(reason));
    ui(() -> {
      var lines = runs.selected().lines().stream().map(RunLog.Line::text).toList();
      assertEquals(2, lines.size(), lines.toString());
      assertEquals(reason + " (cells 11, -64, 11 to 11, -64, 11)", lines.getFirst());
      assertFalse(lines.getLast().contains(reason), lines.toString());
      return null;
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void transportAndMalformedRepliesAreExplainedWithoutFalselyReleasingRunningWork(Theme theme)
      throws Exception {
    open(new JobClient(channel));
    assertCatalogFailureReleasesTheRequest();
    assertMalformedStartKeepsOwnership();
    ui(() -> {
      jobs.close();
      return null;
    });

    open(new JobClient(channel));
    start(REQUEST);
    String missingMethod = "fixture.Worker.readReport()";
    running().future().completeExceptionally(new NoSuchMethodError(missingMethod));
    var lost = await(update -> update.message().contains("may still be running"));
    assertFalse(lost.message().contains(missingMethod));
    assertTrue(lost.message().contains("Check and stop it before trying again"));
    assertTrue(lost.message().contains("does not show what changed in the world"));
    String details = "java.lang.NoSuchMethodError: " + missingMethod;
    var notice = assertLostContactNotice(theme, details);
    assertCancelCanBeRetried(notice, details);
  }

  private void assertCatalogFailureReleasesTheRequest() throws Exception {
    start(REQUEST);
    channel
        .next("ae/job/list")
        .future()
        .completeExceptionally(new IOException("Service disconnected"));
    assertFalse(
        await(update -> update.state().equals("failed"))
            .message()
            .contains("Service disconnected"));
    assertEquals("java.io.IOException: Service disconnected", ui(() -> currentProblem.details()));
    assertFalse(ui(jobs::busy), "A catalog failure occurs before a worker can start");
  }

  private void assertMalformedStartKeepsOwnership() throws Exception {
    start(REQUEST);
    var start = listed();
    start.answer(Map.of("job", JOB, "directory", ".ae/jobs/wrong/"));
    await(update -> update.message().contains("may still be running"));
    ui(() -> {
      assertTrue(jobs.busy());
      assertEquals("language.disconnect", currentProblem.actionId());
      assertThrows(IllegalStateException.class, () -> jobs.start(REQUEST));
      return null;
    });
  }

  private JComponent assertLostContactNotice(Theme theme, String expectedDetails) throws Exception {
    var row =
        ui(() -> {
          StudioTheme.install(theme);
          assertTrue(jobs.busy());
          assertEquals(expectedDetails, currentProblem.details());
          assertEquals("tools.cancel-job", currentProblem.actionId());
          var notice =
              ExtensionWorkspace.noticeRow(
                  "extensionSolveNotice", currentProblem, currentProblem.action());
          StudioTheme.bg(notice, "warning-bg");
          return notice;
        });
    ReviewScreenshotTest.shoot("solve-lost-contact", theme, row, new Dimension(580, 128));
    ui(() -> {
      var details =
          assertInstanceOf(
              JToggleButton.class, ExtensionUiFixture.named(row, "extensionSolveNoticeDetails"));
      assertFalse(details.isSelected());
      details.doClick(0);
      var output =
          assertInstanceOf(
              JTextArea.class, ExtensionUiFixture.named(row, "extensionSolveNoticeDetailsOutput"));
      assertEquals(expectedDetails, output.getText());
      return null;
    });
    ReviewScreenshotTest.shoot("solve-lost-contact-details", theme, row, new Dimension(580, 220));
    return row;
  }

  private void assertCancelCanBeRetried(JComponent notice, String lostContactDetails)
      throws Exception {
    ui(() -> {
      var stop =
          assertInstanceOf(
              JButton.class, ExtensionUiFixture.named(notice, "extensionSolveNoticeAction"));
      assertEquals("tools.cancel-job", stop.getActionCommand());
      stop.doClick(0);
      return null;
    });
    channel
        .next("ae/job/cancel")
        .future()
        .completeExceptionally(new IOException("Cancel disconnected"));
    await(update -> update.message().contains("couldn’t stop"));
    ui(() -> {
      assertTrue(jobs.busy());
      assertEquals(
          lostContactDetails + "\n\njava.io.IOException: Cancel disconnected",
          currentProblem.details());
      currentProblem.action().run();
      return null;
    });
    channel.next("ae/job/cancel").answer(null);
    await(update -> update.state().equals("cancelled"));
    assertFalse(ui(jobs::busy), "A confirmed stop must release the worker");
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void anUnreadableResultEndsTheJobWithoutOpeningReview(boolean refused) throws Exception {
    open(new JobClient(channel));
    start(REQUEST);
    var futureEdit = Map.of("documentChanges", List.of(Map.of("kind", "folder")));
    var reply = result("done", refused ? null : futureEdit);
    if (refused) reply.put("refused", Map.of("reason", "future_reason"));
    running().answer(reply);
    var ended = await(update -> update.message().contains("couldn’t read"));
    assertFalse(ui(jobs::busy), ended.message());
    assertTrue(ended.message().contains("Update Studio"));
    assertTrue(completed.isEmpty());
    start(REQUEST);
    listed();
  }

  @Test
  void unreadableEditWaitsForTheOutstandingCancelEvenIfItFails() throws Exception {
    open(new JobClient(channel));
    start(REQUEST);
    var result = running();
    ui(() -> {
      handle.cancel();
      return null;
    });
    var cancel = channel.next("ae/job/cancel");
    result.answer(result("done", Map.of("documentChanges", List.of(Map.of("kind", "folder")))));
    await(update -> update.message().contains("has ended"));
    assertTrue(ui(jobs::busy));
    assertEquals("The solve has ended", ui(() -> activeLabel));
    cancel.future().completeExceptionally(new IOException("Cancel disconnected"));
    await(update -> update.message().contains("Update Studio"));
    assertFalse(ui(jobs::busy));
    assertTrue(completed.isEmpty());
  }

  @Test
  void foreignResultCannotProduceReviewOrReleaseOwnedWorker() throws Exception {
    open(new JobClient(channel));
    start(REQUEST);
    var result = running();
    var reply = result("done", edit());
    reply.put("job", "0".repeat(64));
    result.answer(reply);
    await(update -> update.message().contains("different solve"));
    ui(() -> {
      assertTrue(jobs.busy());
      assertTrue(completed.isEmpty());
      handle.cancel();
      return null;
    });
    channel.next("ae/job/cancel").answer(null);
    await(update -> update.state().equals("cancelled"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"running", "expired"})
  void ambiguousOutcomeKeepsTheWorkerUntilStopIsConfirmed(String outcome) throws Exception {
    open(new JobClient(channel));
    start(REQUEST);
    running().answer(result(outcome, null));
    await(update -> update.message().contains("may still be running"));
    ui(() -> {
      assertTrue(jobs.busy());
      assertEquals("Solve status unknown", jobs.activeJob());
      assertTrue(completed.isEmpty());
      assertEquals("tools.cancel-job", currentProblem.actionId());
      currentProblem.action().run();
      return null;
    });
    var stop = channel.next("ae/job/cancel");
    assertTrue(ui(jobs::busy));
    assertEquals("Stopping the solve", ui(() -> activeLabel));
    stop.answer(null);
    await(update -> update.state().equals("cancelled"));
    assertFalse(ui(jobs::busy));
  }

  @Test
  void stopFromAnEarlierConnectionCannotCancelTheCurrentSolve() throws Exception {
    var target = new LanguageServer.ElementKey("pad.ae", 3, 0, "de".repeat(32));
    ui(() -> {
      jobs =
          new ExtensionJobs(
              COMPONENT,
              language(LanguageServer.State.READY, target, false),
              editor,
              runs,
              previews,
              notices::add,
              this::problem,
              completed::add,
              () -> {});
      return null;
    });
    var request = Jobs.Request.forElement("profile", "pad");
    start(request);
    running().future().completeExceptionally(new IOException("Original worker disconnected"));
    await(update -> update.message().contains("may still be running"));
    var oldStop = ui(() -> currentProblem.action());
    ui(() -> {
      generation.incrementAndGet();
      jobs.connectionChanged();
      assertFalse(jobs.busy());
      assertNull(currentProblem.action());
      assertTrue(currentProblem.details().contains("Original worker disconnected"));
      return null;
    });
    start(request);
    var result = running();
    ui(() -> {
      oldStop.run();
      assertTrue(jobs.busy());
      return null;
    });
    result.answer(result("done", edit()));
    await(update -> update.state().equals("done"));
    assertTrue(channel.calls.isEmpty());
  }

  @Test
  void completedResultWaitsForOutstandingCancellationBeforeReleasingOwnership() throws Exception {
    open(new JobClient(channel));
    start(REQUEST);
    var result = running();
    ui(() -> {
      handle.cancel();
      return null;
    });
    var cancel = channel.next("ae/job/cancel");
    result.answer(result("done", edit()));
    await(update -> update.message().contains("has ended"));
    ui(() -> {
      assertTrue(jobs.busy());
      assertTrue(completed.isEmpty());
      return null;
    });
    cancel.answer(null);
    var done = await(update -> update.state().equals("done"));
    ui(() -> {
      assertFalse(jobs.busy());
      assertTrue(completed.isEmpty());
      assertTrue(done.message().contains("didn’t open the solve result"));
      return null;
    });
    assertTrue(channel.calls.isEmpty());
  }

  @Test
  void closingRunningAdapterCancelsOnlyItsJobAndDropsQueuedCallbacks() throws Exception {
    open(new JobClient(channel));
    start(REQUEST);
    var result = running();
    ui(() -> {
      channel.progress(JOB, 4, 10L);
      jobs.close();
      return null;
    });
    var cancel = channel.next("ae/job/cancel");
    assertEquals(Map.of("job", JOB), cancel.params());
    cancel.answer(null);
    result.answer(result("done", edit()));
    ui(() -> {
      assertFalse(jobs.busy());
      assertTrue(updates.isEmpty());
      assertTrue(completed.isEmpty());
      assertTrue(notices.isEmpty());
      return null;
    });
    assertTrue(channel.listeners.isEmpty());
  }

  @Test
  void oneBrokenFollowerDoesNotPreventOtherObservationsOrReview() throws Exception {
    open(new JobClient(channel));
    var reports = new ArrayList<Notice>();
    var reporter = ui(() -> ExtensionCalls.listen(COMPONENT, reports::add));
    try {
      start(REQUEST);
      ui(() -> {
        handle.follow(update -> {
          throw new NoSuchMethodError("Broken listener");
        });
        return null;
      });
      var result = running();
      result.answer(result("done", edit()));
      await(update -> update.state().equals("done"));
      ui(() -> {
        assertFalse(jobs.busy());
        assertEquals(List.of(JOB), completed);
        assertTrue(jobs.presentationFailed());
        assertTrue(
            reports.stream().anyMatch(problem -> problem.details().contains("Broken listener")));
        assertTrue(
            reports.stream().noneMatch(problem -> problem.message().contains("Broken listener")));
        assertFalse(notices.stream().anyMatch(text -> text.contains("Broken listener")));
        return null;
      });
    } finally {
      reporter.close();
    }
  }

  private record Call(String method, Map<String, Object> params, CompletableFuture<Object> future) {
    void answer(Object result) {
      // Controlled replies must have the same number types as decoded Engine JSON.
      future.complete(Json.parse(Json.encode(result)));
    }
  }

  private static final class Channel implements ServeChannel {
    private final BlockingQueue<Call> calls = new LinkedBlockingQueue<>();
    private final List<Consumer<Map<String, Object>>> listeners = new CopyOnWriteArrayList<>();

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      assertFalse(
          SwingUtilities.isEventDispatchThread(), "Engine requests must not run on the EDT.");
      if (method.equals("ae/workspace/members")) {
        return CompletableFuture.completedFuture(
            Map.of(
                "compile",
                1L,
                "snapshot",
                params.getOrDefault("snapshot", "a".repeat(64)),
                "versions",
                Map.of(),
                "stale",
                false,
                "element",
                Map.of("kind", "deck", "component", COMPONENT, "name", "crossing"),
                "members",
                List.of(),
                "solved",
                Map.of("solution", "absent")));
      }
      var future = new CompletableFuture<Object>();
      calls.add(new Call(method, params, future));
      return future;
    }

    @Override
    public boolean notify(String method, Map<String, Object> params, Object coalesceKey) {
      throw new AssertionError("Job adapters do not expose notifications.");
    }

    @Override
    public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      assertEquals("ae/job/progress", method);
      listeners.add(listener);
      return () -> listeners.remove(listener);
    }

    Call next(String method) throws Exception {
      var call = calls.poll(5, TimeUnit.SECONDS);
      assertNotNull(call, "No request for " + method);
      assertEquals(method, call.method());
      return call;
    }

    void progress(String job, long done, Long total) {
      var params = new HashMap<String, Object>();
      params.put("job", job);
      params.put("done", done);
      params.put("total", total);
      var decoded = Json.object(Json.parse(Json.encode(params)));
      for (var listener : listeners) listener.accept(decoded);
    }
  }
}
