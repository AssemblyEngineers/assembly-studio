package org.assemblyengine.studio.workspace.findings;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.AbstractList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.CatalogEntry;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.workspace.DesignEditUndoTest;
import org.assemblyengine.studio.workspace.StandaloneEditorFixture;
import org.assemblyengine.studio.workspace.editor.FindingFix;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class FindingFixReviewTest {
  private static final Path SITE = Path.of("site.ae");
  private static final String TEXT = "alpha beta\n";
  private static final Diagnostic ALPHA = finding(0, 5, "First finding", "Replace first");
  private static final Diagnostic BETA = finding(6, 10, "Second finding", "Replace second");
  private static final Diagnostic MANUAL = finding(10, 10, "Manual finding", "");
  private static final Diagnostic REMOVED = finding(1, 4, "Removed finding", "Replace removed");

  private enum InputChange {
    CONNECTION,
    BINDING,
    CATALOG,
    VERSION;

    void change(Engine engine) {
      switch (this) {
        case CONNECTION -> engine.connection++;
        case BINDING -> engine.binding = "second binding";
        case CATALOG ->
            engine.catalog =
                Optional.of(
                    new CatalogEntry(
                        ALPHA.code(),
                        "First finding",
                        "error",
                        "Choose another block",
                        "",
                        "kernel",
                        "quality",
                        false));
        case VERSION -> engine.version++;
      }
    }
  }

  @Test
  void identifiesOverlappingAlternativesAndRejectsAChangedEditWithTheSameTitle(
      @TempDir Path directory) throws Exception {
    var fixture = Fixture.open(directory, List.of(ALPHA, BETA, MANUAL, REMOVED));
    try {
      var rows = fixture.previewAlternatives();
      assertEquals(
          List.of(ALPHA, BETA, MANUAL),
          rows.stream().map(FindingFixReview.Row::diagnostic).toList());
      assertEquals(List.of(BETA), rows.get(0).conflicts());
      assertNotNull(rows.get(0).conflictReason());
      assertEquals(List.of(ALPHA), rows.get(1).conflicts());
      assertFalse(rows.get(2).applicable());
      assertNotNull(rows.get(2).reason());
      var row = rows.getFirst();
      SwingUtilities.invokeAndWait(() -> {
        fixture.review.accept(row);
        fixture.review.accept(row);
      });
      fixture.reply(ALPHA, "different edit, same title");
      assertEquals("The engine’s fix changed. Review it again.", fixture.settled().message());
      assertTrue(fixture.engine.requests.isEmpty());
      assertEquals(TEXT, onEdt(fixture.editor.source()::getText));
      assertEquals(TEXT, Files.readString(fixture.root.resolve(SITE)));

      var fresh = fixture.previewAlternatives().get(1);
      SwingUtilities.invokeAndWait(() -> fixture.review.accept(fresh));
      fixture.reply(BETA, "second");
      assertEquals("Fix applied to the open design file.", fixture.settled().message());
      assertEquals("second beta\n", onEdt(fixture.editor.source()::getText));
      assertEquals(TEXT, Files.readString(fixture.root.resolve(SITE)));
    } finally {
      fixture.close();
    }
  }

  @Test
  void retiresLateEngineRepliesAndLocalExclusionsEvenWhenTheFilterIsUnchanged(
      @TempDir Path directory) throws Exception {
    var fixture = Fixture.open(directory, List.of(ALPHA));
    try {
      SwingUtilities.invokeAndWait(() -> {
        fixture.engine.disagree = true;
        fixture.review.refresh();
        fixture.engine.disagree = false;
        fixture.review.refresh();
      });
      var old = fixture.engine.take();
      SwingUtilities.invokeAndWait(fixture.review::refresh);
      var fresh = fixture.engine.take();
      assertTrue(old.reply.cancelled.get());
      old.reply.complete(fixture.offer(ALPHA, "retired result"));
      fresh.reply.complete(fixture.offer(ALPHA, "latest result"));
      var row = fixture.settled().rows().getFirst();
      assertEquals("latest result", row.snippets().getFirst().after());
      assertSame(ALPHA, row.diagnostic());
      SwingUtilities.invokeAndWait(() -> {
        fixture.review.accept(row);
        fixture.editor.source().setCaretPosition(1);
      });
      fixture.reply(ALPHA, "latest result");
      assertTrue(fixture.settled().message().contains("changed"));
      assertEquals(TEXT, onEdt(fixture.editor.source()::getText));
    } finally {
      fixture.close();
    }
  }

  @Test
  void clearingAReviewAfterTheEditorQueuedTheWriteStillRefusesIt(@TempDir Path directory)
      throws Exception {
    var fixture = Fixture.open(directory, List.of(ALPHA));
    try {
      SwingUtilities.invokeAndWait(fixture.review::refresh);
      fixture.reply(ALPHA, "stone");
      var row = fixture.settled().rows().getFirst();
      var admitted = new AtomicBoolean();
      SwingUtilities.invokeAndWait(() -> {
        fixture.operations.onAvailabilityChanged(() -> {
          if (fixture.operations.writing() && admitted.compareAndSet(false, true))
            fixture.review.clear();
        });
        fixture.review.accept(row);
      });
      fixture.reply(ALPHA, "stone");
      assertTrue(fixture.settled().rows().isEmpty());
      DesignEditUndoTest.awaitIdle(fixture.operations);
      assertTrue(admitted.get());
      assertEquals(TEXT, onEdt(fixture.editor.source()::getText));
      assertEquals(TEXT, Files.readString(fixture.root.resolve(SITE)));
      assertEquals("Undo", onEdt(() -> fixture.editor.panel().historyName(false, true)));
    } finally {
      fixture.close();
    }
  }

  @ParameterizedTest
  @EnumSource(InputChange.class)
  void refusesAnUnchangedOfferFromDifferentEngineInputs(InputChange change, @TempDir Path directory)
      throws Exception {
    var fixture = Fixture.open(directory, List.of(ALPHA));
    try {
      SwingUtilities.invokeAndWait(fixture.review::refresh);
      fixture.reply(ALPHA, "stone");
      var row = fixture.settled().rows().getFirst();
      SwingUtilities.invokeAndWait(() -> {
        fixture.review.accept(row);
        change.change(fixture.engine);
      });
      fixture.reply(ALPHA, "stone");
      assertTrue(fixture.settled().message().contains("changed"));
      assertEquals(TEXT, onEdt(fixture.editor.source()::getText));
      assertEquals(TEXT, Files.readString(fixture.root.resolve(SITE)));
    } finally {
      fixture.close();
    }
  }

  /// The reply is read away from the event thread, in a future that keeps an `Error` to itself.
  @Test
  void aReplyStudioCannotReadEndsTheReviewAtOnce(@TempDir Path directory) throws Exception {
    var fixture = Fixture.open(directory, List.of(ALPHA));
    try {
      SwingUtilities.invokeAndWait(fixture.review::refresh);
      fixture
          .engine
          .take()
          .reply()
          .complete(
              new AbstractList<>() {
                @Override
                public Object get(int index) {
                  throw new OutOfMemoryError("Java heap space");
                }

                @Override
                public int size() {
                  throw new OutOfMemoryError("Java heap space");
                }
              });

      var row = fixture.settled().rows().getFirst();
      assertEquals("The engine couldn’t check this fix.", row.reason());
      assertFalse(row.applicable());
    } finally {
      fixture.close();
    }
  }

  private static Diagnostic finding(int start, int end, String message, String title) {
    return new Diagnostic(
        SITE.toString(), 0, start, end, 1, "AE3003", "wall", "invalid", message, null, "", title);
  }

  private record Fixture(
      Path root,
      Engine engine,
      StandaloneEditorFixture editor,
      SessionOperations operations,
      FindingFixReview review,
      LinkedBlockingQueue<FindingFixReview.Update> updates) {
    static Fixture open(Path directory, List<Diagnostic> filter) throws Exception {
      var root = directory.toRealPath();
      Files.writeString(root.resolve(SITE), TEXT);
      var engine = new Engine();
      var operations = new SessionOperations();
      var editor = StandaloneEditorFixture.open(root, SITE, operations, engine.server);
      var updates = new LinkedBlockingQueue<FindingFixReview.Update>();
      var review =
          onEdt(() ->
              new FindingFixReview(
                  engine.server, editor.panel(), root, () -> filter, updates::add));
      return new Fixture(root, engine, editor, operations, review, updates);
    }

    List<FindingFixReview.Row> previewAlternatives() throws Exception {
      SwingUtilities.invokeAndWait(review::refresh);
      reply(ALPHA, "first");
      reply(BETA, "second");
      return settled().rows();
    }

    void reply(Diagnostic diagnostic, String replacement) throws Exception {
      var request = engine.take();
      assertEquals(FindingFix.range(diagnostic), request.params().get("range"));
      request.reply().complete(offer(diagnostic, replacement));
    }

    List<Map<String, Object>> offer(Diagnostic diagnostic, String replacement) {
      // Both alternatives edit the same span, even though the original findings are disjoint.
      var edit = Map.of("range", FindingFix.range(ALPHA), "newText", replacement);
      var evidence =
          Map.of(
              "range",
              FindingFix.range(diagnostic),
              "code",
              diagnostic.code(),
              "message",
              diagnostic.message());
      return List.of(
          Map.of(
              "kind",
              "quickfix",
              "title",
              diagnostic.fixTitle(),
              "diagnostics",
              List.of(evidence),
              "edit",
              Map.of("changes", Map.of(root.resolve(SITE).toUri().toString(), List.of(edit)))));
    }

    FindingFixReview.Update settled() throws InterruptedException {
      while (true) {
        var update = updates.poll(5, TimeUnit.SECONDS);
        if (update == null) throw new AssertionError("The review did not finish.");
        if (!update.busy()) return update;
      }
    }

    void close() throws Exception {
      SwingUtilities.invokeAndWait(review::close);
      editor.close();
    }
  }

  private record Request(Map<?, ?> params, Reply reply) {}

  private static final class Reply extends CompletableFuture<Object> {
    final AtomicBoolean cancelled = new AtomicBoolean();

    @Override
    public boolean cancel(boolean mayInterruptIfRunning) {
      cancelled.set(true);
      return false;
    }
  }

  private static final class Engine {
    private final LinkedBlockingQueue<Request> requests = new LinkedBlockingQueue<>();
    private final Map<Path, String> documents = new ConcurrentHashMap<>();
    private final LanguageServer server;
    private boolean disagree;
    private long connection = 1;
    private String binding = "first binding";
    private Optional<CatalogEntry> catalog = Optional.empty();
    private int version = 1;

    Engine() {
      var fallback = new UnavailableLanguageServer();
      server =
          (LanguageServer)
              Proxy.newProxyInstance(
                  LanguageServer.class.getClassLoader(),
                  new Class<?>[] {LanguageServer.class},
                  (proxy, method, args) ->
                      switch (method.getName()) {
                        case "state" -> LanguageServer.State.PAUSED;
                        case "checkingDesign" -> false;
                        case "connectionGeneration" -> connection;
                        case "elementsSnapshot" -> Optional.of(binding);
                        case "catalog" -> catalog;
                        case "diagnostics" -> List.of(ALPHA, BETA, MANUAL);
                        case "openDocument", "changeDocument" ->
                            documents.put((Path) args[0], (String) args[1]);
                        case "buffer" ->
                            Optional.ofNullable(disagree ? null : documents.get(args[0]));
                        case "fileVersions" ->
                            documents.isEmpty() ? Map.of() : Map.of(SITE.toString(), version);
                        case "request" -> reply(args[0], args[1]);
                        default -> method.invoke(fallback, args);
                      });
    }

    private Reply reply(Object method, Object params) {
      assertEquals("textDocument/codeAction", method);
      var reply = new Reply();
      requests.add(new Request((Map<?, ?>) params, reply));
      return reply;
    }

    Request take() throws InterruptedException {
      var request = requests.poll(5, TimeUnit.SECONDS);
      assertNotNull(request, "Expected a code action request");
      return request;
    }
  }
}
