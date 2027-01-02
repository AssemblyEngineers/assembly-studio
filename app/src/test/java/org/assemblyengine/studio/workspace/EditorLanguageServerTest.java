package org.assemblyengine.studio.workspace;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Point;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.swing.JComponent;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.StudioDocument.SaveResult;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.SavedDocumentWrites;
import org.assemblyengine.studio.lsp.SiteWatchTestSupport;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.EditorTestHooks;
import org.assemblyengine.studio.workspace.editor.LanguageLocationPicker;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class EditorLanguageServerTest {
  private static final Path SITE = Path.of("site.ae");
  private static final String ORIGINAL = "before\n";
  private static final String TYPED = "xybefore\n";
  private static final String FORMATTING = "textDocument/formatting";
  private static final String COMPLETION = "textDocument/completion";
  @TempDir Path temporary;

  @Test
  void typingCoalescesAtTheLiveCaretAndManualCompletionWins() throws Exception {
    var root = temporary.toRealPath();
    int lines = 2_048;
    var initial = ("# " + "word ".repeat(24) + "\n").repeat(lines);
    Files.writeString(root.resolve(SITE), initial);
    var server = new ManualLanguageReplies();
    var editor =
        StandaloneEditorFixture.open(root, SITE, new SessionOperations(), server.service());
    var shown = new ArrayList<LanguageServer.Completions>();
    try {
      var source = editor.source();
      var panel = editor.panel();
      SwingUtilities.invokeAndWait(() -> {
        EditorTestHooks.completionDisplay(panel, (owner, result) -> shown.add(result));
        source.setCaretPosition(initial.length());
        type(source, "al");
        assertTrue(server.pending.isEmpty());
      });
      var automatic = server.awaitCompletion();
      assertEquals(position(lines, 2), automatic.params().get("position"));
      assertEquals(
          Map.of("uri", root.resolve(SITE).toUri().toString()),
          automatic.params().get("textDocument"));
      assertTrue(server.saw("changeDocument", SITE, initial + "al"));
      var choice =
          Map.of("label", "Alpha", "insertText", "alpha", "data", Map.of("required", true));
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(server.pending.isEmpty());
        automatic.reply().complete(Map.of("items", List.of(choice)));
        panel.complete();
      });
      var manual = server.awaitCompletion();
      assertEquals(automatic.params(), manual.params());
      manual.reply().complete(List.of(choice));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(1, shown.size());
        var item = shown.getFirst().items().getFirst();
        assertEquals("Alpha", item.label());
        assertTrue(item.required());
        assertEquals(initial + "al", source.getText());
        type(source, "p");
      });
      var next = server.awaitCompletion();
      assertEquals(position(lines, 3), next.params().get("position"));
      next.reply().complete(List.of(choice));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(2, shown.size());
        assertEquals("alpha", shown.getLast().items().getFirst().insert());
        assertEquals(initial + "alp", source.getText());
        type(source, "x");
      });
      server.awaitCompletion().reply().complete(List.of());
      SwingUtilities.invokeAndWait(() -> assertEquals(2, shown.size()));
    } finally {
      editor.close();
    }
  }

  @Test
  void completionDiscardsRepliesAfterDismissalEditsAndConnectionChanges() throws Exception {
    var root = temporary.toRealPath();
    Files.writeString(root.resolve(SITE), ORIGINAL);
    var server = new ManualLanguageReplies();
    var editor =
        StandaloneEditorFixture.open(root, SITE, new SessionOperations(), server.service());
    var shown = new ArrayList<LanguageServer.Completions>();
    try {
      var source = editor.source();
      var panel = editor.panel();
      SwingUtilities.invokeAndWait(() -> {
        EditorTestHooks.completionDisplay(panel, (owner, result) -> shown.add(result));
        type(source, "a");
      });
      var dismissed = server.awaitCompletion();
      var reply = List.of(Map.of("label", "alpha"));
      SwingUtilities.invokeAndWait(() -> {
        dismissed.reply().complete(reply);
        escape(source);
        type(source, "b");
      });
      var edited = server.awaitCompletion();
      SwingUtilities.invokeAndWait(() -> {
        source.setText("ab");
        assertTrue(edited.reply().isCancelled());
        source.setCaretPosition(2);
        type(source, "c");
      });
      var disconnected = server.awaitCompletion();
      SwingUtilities.invokeAndWait(() -> {
        server.restartConnection();
        disconnected.reply().complete(reply);
        panel.complete();
        source.select(0, 1);
        source.setCaretPosition(3);
        server.reply(COMPLETION, reply);
      });
      SwingUtilities.invokeAndWait(() -> assertTrue(shown.isEmpty()));
    } finally {
      editor.close();
    }
  }

  @Test
  void loadsLocksAndEscapeDuringThePauseDoNotStartCompletion() throws Exception {
    var root = temporary.toRealPath();
    Files.writeString(root.resolve(SITE), ORIGINAL);
    var server = new ManualLanguageReplies();
    var editor =
        StandaloneEditorFixture.open(root, SITE, new SessionOperations(), server.service());
    try {
      var source = editor.source();
      var elapsed = new CompletableFuture<Void>();
      SwingUtilities.invokeAndWait(() -> {
        type(source, "a");
        escape(source);
        source.setText("word");
        source.setCaretPosition(4);
        source.setEditable(false);
        editor.panel().complete();
        var timer = new Timer(500, event -> elapsed.complete(null));
        timer.setRepeats(false);
        timer.start();
      });
      elapsed.get(5, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> assertTrue(server.pending.isEmpty()));
    } finally {
      editor.close();
    }
  }

  private static void type(RSyntaxTextArea source, String text) {
    for (char key : text.toCharArray()) {
      var event = new KeyEvent(source, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED, key);
      assertTrue(SwingUtilities.processKeyBindings(event));
    }
  }

  private static void escape(RSyntaxTextArea source) {
    var event =
        new KeyEvent(
            source, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ESCAPE, KeyEvent.CHAR_UNDEFINED);
    for (var listener : source.getKeyListeners()) listener.keyPressed(event);
  }

  @Test
  void syncAndGuardFormatting() throws Exception {
    var root = Files.createDirectory(temporary.resolve("site")).toRealPath();
    Files.writeString(root.resolve(SITE), ORIGINAL);
    var other = Files.writeString(root.resolve("other.ae"), "other\n");
    var outside = Files.writeString(temporary.resolve("outside.ae"), "outside\n");
    var server = new ManualLanguageReplies();
    var operations = new SessionOperations();
    var editor = StandaloneEditorFixture.open(root, SITE, operations, server.service());
    try {
      var scenario = new LanguageScenario(editor.panel(), editor.source(), operations, server);
      scenario.formatOnlyAnUnchangedEditableBuffer();
      scenario.rejectInvalidFormattingRanges();
      scenario.showCompletionOnReply();
      scenario.rejectStaleAndInvalidDefinitions(other, outside);
      scenario.chooseReferencesOnTheOriginalConnection(other);
      scenario.useTheContextMenusReplyAtTheClickedPosition(other);
      scenario.saveAndReportTheBuffer(root, root.relativize(other));
    } finally {
      editor.close();
    }
    assertTrue(server.saw("closeDocument", SITE, null), "closing the editor closes the overlay");
  }

  @Test
  void savePublishesWithoutReclaimingAnExternalWrite() throws Exception {
    var root = temporary.toRealPath();
    var target = Files.writeString(root.resolve(SITE), ORIGINAL);
    var edit = "# Studio save\n";
    var snapshot = ORIGINAL + edit;
    var server = new ManualLanguageReplies(SaveDispatch.PUBLICATION_ONLY);
    var editor =
        StandaloneEditorFixture.open(root, SITE, new SessionOperations(), server.service());
    try {
      var save = stageSiteSave(editor.panel(), editor.source(), edit);
      try {
        assertTrue(
            SiteWatchTestSupport.isOwnWrite(server.writes, root, target),
            "the worker registers the write before publication");
        Files.writeString(target, "# Independent edit\n");
        assertFalse(
            SiteWatchTestSupport.isOwnWrite(server.writes, root, target),
            "the watcher retires the save record when it sees the independent edit");
        assertTrue(onEdt(server.saves::isEmpty), "the save notification is still pending");
      } finally {
        save.publish();
      }
      assertEquals(
          List.of(new DocumentSave(SITE, snapshot)), onEdt(() -> List.copyOf(server.saves)));

      Files.writeString(target, snapshot);
      assertFalse(
          SiteWatchTestSupport.isOwnWrite(server.writes, root, target),
          "restoring the saved bytes is an outside write even after Studio publishes its save");
    } finally {
      editor.close();
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void definitionOpensOnlyAStillLockedWorldLibrarySource(boolean unlinkBeforeDelivery)
      throws Exception {
    var root = temporary.toRealPath();
    var digest = "d".repeat(64);
    var source = Path.of("bay/floor.ae");
    var target = Path.of(".ae-world/libraries", digest, "deck.ae");
    Files.createDirectories(root.resolve(target).getParent());
    Files.createDirectories(root.resolve("bay"));
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.writeString(root.resolve("bay/assembly.ae"), "assembly bay {}");
    Files.writeString(root.resolve(WorldFormat.FORMAT), WorldFormat.newDeclaration("hall", "bay"));
    Files.writeString(
        root.resolve("world.lock"),
        "{\"components\":{},\"libraries\":{\"fixture.halls\":\"sha256:" + digest + "\"}}");
    Files.writeString(root.resolve(source), ORIGINAL);
    Files.writeString(root.resolve(target), "# deck\n");
    var point = new WorldInspection.Point(0, 0, 0);
    var assembly = new WorldInspection.Assembly("bay", "minecraft:overworld", point, point);
    var site =
        DemoSite.openWorld(
            new WorldInspection.World(WorldFormat.read(root, "hall", "bay"), assembly, null));
    var server = new ManualLanguageReplies();
    var operations = new SessionOperations();
    var editor = StandaloneEditorFixture.open(site, source, operations, server.service());
    try {
      var panel = editor.panel();
      var scenario = new LanguageScenario(panel, editor.source(), operations, server);
      var jump = scenario.requestDefinitionLoad(location(root.resolve(target), range(0, 2, 0, 6)));
      if (unlinkBeforeDelivery) {
        Files.writeString(root.resolve("world.lock"), "{\"components\":{},\"libraries\":{}}");
        SwingUtilities.invokeAndWait(() -> {
          jump.run();
          assertEquals(source, panel.currentFile());
          assertFalse(panel.hasTab(target));
          assertFalse(panel.isBusy());
        });
        assertFalse(server.saw("openDocument", target, "# deck\n"));
        return;
      }
      SwingUtilities.invokeAndWait(() -> {
        jump.run();
        assertEquals(target, panel.currentFile());
        assertEquals(2, panel.selectedEditor().area().getCaretPosition());
        assertFalse(panel.selectedEditor().area().isEditable());
        assertTrue(panel.goBack());
        assertEquals(source, panel.currentFile());
      });
    } finally {
      editor.close();
    }
  }

  @Test
  void explicitNavigationSupersedesADefinitionEvenWhenTheCaretStaysInPlace() throws Exception {
    var root = Files.createDirectory(temporary.resolve("site")).toRealPath();
    Files.writeString(root.resolve(SITE), ORIGINAL);
    var destination = Files.writeString(root.resolve("target.ae"), "target\n");
    var server = new ManualLanguageReplies();
    var operations = new SessionOperations();
    var editor = StandaloneEditorFixture.open(root, SITE, operations, server.service());
    try {
      var panel = editor.panel();
      var scenario = new LanguageScenario(panel, editor.source(), operations, server);
      SwingUtilities.invokeAndWait(() -> editor.source().setCaretPosition(0));
      var delayed = scenario.requestDefinitionLoad(location(destination, range(0, 1, 0, 2)));
      SwingUtilities.invokeAndWait(() -> {
        assertNull(panel.goToLine("1:1"));
        delayed.run();
        assertEquals(SITE, panel.currentFile(), "the older jump cannot select another tab");
        assertEquals(0, editor.source().getCaretPosition());
        assertFalse(panel.isBusy(), "the superseded read has finished");
      });
      var current = scenario.requestDefinitionLoad(location(destination, range(0, 1, 0, 2)));
      SwingUtilities.invokeAndWait(() -> {
        current.run();
        assertEquals(Path.of("target.ae"), panel.currentFile());
        assertEquals(1, panel.selectedEditor().area().getCaretPosition());
        assertTrue(panel.goBack(), "the successful definition adds a history entry");
        assertEquals(SITE, panel.currentFile());
        panel.definition();
        var waiting = server.takeRequest().reply();
        assertTrue(panel.closeCurrent());
        assertTrue(waiting.isCancelled(), "closing the source tab cancels its outstanding query");
      });
    } finally {
      editor.close();
    }
  }

  @Test
  void aBlockedDefinitionReportsUnavailabilityWhileItsSourceStillMatches() throws Exception {
    var root = Files.createDirectory(temporary.resolve("site")).toRealPath();
    Files.writeString(root.resolve(SITE), ORIGINAL);
    var destination = Files.writeString(root.resolve("target.ae"), "target\n");
    var server = new ManualLanguageReplies();
    var operations = new SessionOperations();
    var site = DemoSite.openLocal(root);
    var status = new ArrayList<String>();
    var opened = new CompletableFuture<EditorPanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var panel = new EditorPanel(site, status::add, ignored -> null, operations, server.service());
      panel.openForDrawing(SITE, () -> opened.complete(panel));
    });
    var panel = opened.get(5, TimeUnit.SECONDS);
    try {
      var source = onEdt(() -> panel.selectedEditor().area());
      var scenario = new LanguageScenario(panel, source, operations, server);
      var result = location(destination, range(0, 1, 0, 2));
      var delayed = scenario.requestDefinitionLoad(result);
      SwingUtilities.invokeAndWait(() -> {
        panel.setFileOperationBusy(true);
        delayed.run();
        assertEquals("target.ae:1:2 is no longer available.", status.getLast());
        assertEquals(SITE, panel.currentFile());
        assertFalse(panel.opening());
        panel.setFileOperationBusy(false);
      });
      var invalid = scenario.requestDefinitionLoad(location(destination, range(0, 1, 0, 30)));
      SwingUtilities.invokeAndWait(() -> {
        status.clear();
        invalid.run();
        assertEquals(List.of("target.ae:1:2 is no longer available."), status);
        assertEquals(SITE, panel.currentFile());
      });
    } finally {
      SwingUtilities.invokeAndWait(panel::dispose);
    }
  }

  @Test
  void aSourceEditDuringDestinationRegistrationRetiresTheDefinition() throws Exception {
    var root = Files.createDirectory(temporary.resolve("site")).toRealPath();
    Files.writeString(root.resolve(SITE), ORIGINAL);
    var destination = Files.writeString(root.resolve("target.ae"), "target\n");
    var target = Path.of("target.ae");
    var server = new ManualLanguageReplies();
    var operations = new SessionOperations();
    var editor = StandaloneEditorFixture.open(root, SITE, operations, server.service());
    try {
      var panel = editor.panel();
      var scenario = new LanguageScenario(panel, editor.source(), operations, server);
      var result = location(destination, range(0, 1, 0, 2));
      var delayed = scenario.requestDefinitionLoad(result);
      SwingUtilities.invokeAndWait(() -> {
        server.opened =
            file -> {
              if (file.equals(target)) editor.source().insert("x", 0);
            };
        delayed.run();
        assertEquals(SITE, panel.currentFile());
        assertFalse(panel.hasTab(target));
        assertFalse(panel.canGoBack());
        server.opened = file -> {};
      });
      var current = scenario.requestDefinitionLoad(result);
      SwingUtilities.invokeAndWait(() -> {
        current.run();
        assertEquals(target, panel.currentFile(), "the jump may add its own destination overlay");
        assertEquals(2, panel.caretColumn());
      });
    } finally {
      editor.close();
    }
  }

  @Test
  void registeredHelpQueriesTheCaretAndCancelsWhenItsTabCloses() throws Exception {
    var root = Files.createDirectory(temporary.resolve("site")).toRealPath();
    Files.writeString(root.resolve(SITE), ORIGINAL);
    var server = new ManualLanguageReplies();
    var editor =
        StandaloneEditorFixture.open(root, SITE, new SessionOperations(), server.service());
    try {
      SwingUtilities.invokeAndWait(() -> {
        var panel = editor.panel();
        var source = editor.source();
        panel.bindActions(hoverActions(panel));
        source.setCaretPosition(3);
        var key = Actions.get("go.hover").keyStroke();
        var binding = source.getInputMap().get(key);
        assertEquals("go.hover", binding);
        source
            .getActionMap()
            .get(binding)
            .actionPerformed(new ActionEvent(source, ActionEvent.ACTION_PERFORMED, "go.hover"));
        var request = server.takeRequest();
        assertEquals("textDocument/hover", request.method());
        assertEquals(position(0, 3), request.params().get("position"));
        assertTrue(panel.closeCurrent());
        assertTrue(request.reply().isCancelled(), "a closed tab cannot publish language help");
      });
    } finally {
      editor.close();
    }
  }

  private static ActionContext hoverActions(EditorPanel panel) {
    return new ActionContext() {
      public void run(String id) {
        assertEquals("go.hover", id);
        panel.hover();
      }

      public String commandLine(String id) {
        return null;
      }

      public void status(String text) {}
    };
  }

  private static StagedSave stageSiteSave(EditorPanel panel, RSyntaxTextArea source, String edit)
      throws Exception {
    var delivery = new CompletableFuture<Runnable>();
    var saved = new CompletableFuture<EditorPanel.SaveOutcome>();
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(panel.selectPath(SITE));
      EditorTestHooks.saveDelivery(panel, delivery::complete);
      source.append(edit);
      panel.saveCurrent(saved::complete);
    });
    return new StagedSave(delivery.get(5, TimeUnit.SECONDS), saved);
  }

  private record StagedSave(Runnable delivery, CompletableFuture<EditorPanel.SaveOutcome> saved) {
    void publish() throws Exception {
      SwingUtilities.invokeAndWait(delivery);
      var outcome = saved.get(5, TimeUnit.SECONDS);
      assertEquals(SaveResult.SAVED, outcome.result(), outcome.toString());
    }
  }

  private record LanguageScenario(
      EditorPanel panel,
      RSyntaxTextArea source,
      SessionOperations operations,
      ManualLanguageReplies server) {

    void formatOnlyAnUnchangedEditableBuffer() throws Exception {
      var format = formatEdit(range(0, 0, 1, 0), "formatted\n");
      SwingUtilities.invokeAndWait(() -> {
        source.setCaretPosition(0);
        source.replaceSelection("x");
        panel.formatDocument();
        source.replaceSelection("y");
      });
      reply(FORMATTING, List.of(format));
      assertText(TYPED, "a reply for old text is ignored");

      SwingUtilities.invokeAndWait(() -> {
        panel.formatDocument();
        operations.setFormatLocked(true);
      });
      reply(FORMATTING, List.of(format));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(TYPED, source.getText(), "a format lock supersedes the request");
        operations.setFormatLocked(false);
        panel.formatDocument();
        source.setEditable(false);
      });
      reply(FORMATTING, List.of(format));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(TYPED, source.getText(), "a read-only source must not change");
        source.setEditable(true);
        panel.formatDocument();
      });
      SwingTestSignals.awaitText(
          source,
          "formatted\n"::equals,
          () -> server.reply(FORMATTING, List.of(format)),
          "the full-document formatting edit");
      SwingUtilities.invokeAndWait(() -> source.undoLastAction());
      assertText(TYPED, "one undo reverses formatting");
    }

    void rejectInvalidFormattingRanges() throws Exception {
      var full = formatEdit(range(0, 0, 1, 0), "formatted\n");
      rejectFormat(List.of(formatEdit(range(0, 0, 0, 1), "bad")), TYPED, "partial edit");
      rejectFormat(List.of(full, full), TYPED, "multiple edits");
      rejectFormat(List.of(formatEdit(range(0, 0, 1.5, 0), "bad")), TYPED, "fractional line");

      var utf16 = "😀\r\n";
      SwingUtilities.invokeAndWait(() -> source.setText(utf16));
      rejectFormat(List.of(formatEdit(range(0, 0, 0, 1), "bad")), utf16, "split surrogate");
      rejectFormat(List.of(formatEdit(range(0, 0, 0, 3), "bad")), utf16, "column inside CRLF");
      SwingUtilities.invokeAndWait(() -> source.setText(TYPED));
      assertTrue(
          server.saw("openDocument", SITE, ORIGINAL), "the initial buffer reached the server");
      assertTrue(server.saw("changeDocument", SITE, TYPED), "the typed buffer reached the server");
    }

    private void rejectFormat(Object edits, String unchanged, String reason) throws Exception {
      SwingUtilities.invokeAndWait(panel::formatDocument);
      reply(FORMATTING, edits);
      assertText(unchanged, reason);
    }

    void showCompletionOnReply() throws Exception {
      var shown = new AtomicReference<LanguageServer.Completions>();
      SwingUtilities.invokeAndWait(() -> {
        EditorTestHooks.completionDisplay(panel, (editor, result) -> shown.set(result));
        panel.complete();
        assertNull(shown.get(), "completion waits for the server");
      });
      reply("textDocument/completion", List.of(Map.of("label", "example")));
      SwingUtilities.invokeAndWait(() -> {
        var result = shown.get();
        assertNotNull(result, "the completion reply should be displayed");
        assertEquals("example", result.items().getFirst().insert());
      });
    }

    void rejectStaleAndInvalidDefinitions(Path other, Path outside) throws Exception {
      SwingUtilities.invokeAndWait(() -> source.setCaretPosition(2));
      var stale = requestDefinitionLoad(location(other, range(0, 1, 0, 2)));
      SwingUtilities.invokeAndWait(() -> {
        source.setCaretPosition(0);
        stale.run();
        assertEquals(SITE, panel.currentFile(), "a delayed definition cannot move a new caret");
      });
      var invalid = requestDefinitionLoad(location(other, range(0, 0, 0, 99)));
      SwingUtilities.invokeAndWait(() -> {
        invalid.run();
        EditorTestHooks.diagnosticDelivery(panel, SwingUtilities::invokeLater);
        assertEquals(SITE, panel.currentFile(), "a range outside the target buffer is refused");
      });

      rejectDefinition(location(other, range(0.5, 0, 0, 1)), "a fractional line is invalid");
      rejectDefinition(location(outside, range(0, 0, 0, 0)), "definitions stay within the site");
    }

    private Runnable requestDefinitionLoad(Map<String, Object> location) throws Exception {
      var delivery = new CompletableFuture<Runnable>();
      SwingUtilities.invokeAndWait(() -> {
        EditorTestHooks.diagnosticDelivery(panel, delivery::complete);
        panel.definition();
      });
      reply("textDocument/definition", location);
      return delivery.get(5, TimeUnit.SECONDS);
    }

    private void rejectDefinition(Map<String, Object> location, String reason) throws Exception {
      SwingUtilities.invokeAndWait(panel::definition);
      reply("textDocument/definition", location);
      SwingUtilities.invokeAndWait(() -> assertEquals(SITE, panel.currentFile(), reason));
    }

    void chooseReferencesOnTheOriginalConnection(Path other) throws Exception {
      var place = location(other, range(0, 0, 0, 1));
      SwingUtilities.invokeAndWait(() -> {
        EditorTestHooks.languageLocationChoice(
            panel,
            choices -> {
              server.restartConnection();
              return choices.getFirst();
            });
        panel.references();
      });
      reply("textDocument/references", List.of(place, place));
      SwingUtilities.invokeAndWait(() ->
          assertEquals(SITE, panel.currentFile(), "the connection changed during the choice"));

      var shown = new AtomicReference<Object>();
      SwingUtilities.invokeAndWait(() -> {
        EditorTestHooks.languageLocationChoice(
            panel,
            choices -> {
              assertEquals(1, choices.size());
              var rendered = LanguageLocationPicker.locationsList(choices);
              var row =
                  rendered
                      .getCellRenderer()
                      .getListCellRendererComponent(rendered, choices.getFirst(), 0, false, false);
              assertEquals(
                  "other.ae:1:1", ((JComponent) row).getAccessibleContext().getAccessibleName());
              shown.set(choices.getFirst());
              return null;
            });
        panel.references();
      });
      reply("textDocument/references", List.of(place));
      SwingUtilities.invokeAndWait(() -> {
        assertNotNull(shown.get(), "a single reference still asks before navigating");
        assertEquals(SITE, panel.currentFile());
      });
    }

    void useTheContextMenusReplyAtTheClickedPosition(Path other) throws Exception {
      var menu =
          onEdt(() -> {
            panel.bindActions(hoverActions(panel));
            source.select(0, 4);
            return panel.contextMenuAt(panel.selectedEditor(), 2, new Point());
          });
      SwingUtilities.invokeAndWait(() -> {
        var replies =
            Map.of(
                "textDocument/definition", location(other, range(0, 0, 0, 1)),
                "textDocument/references", List.of(),
                "textDocument/hover", Map.of("contents", Map.of("value", "Member documentation.")));
        var unanswered = new HashSet<>(replies.keySet());
        while (!unanswered.isEmpty()) {
          var request = server.takeRequest();
          assertEquals(position(0, 2), request.params().get("position"), request.method());
          assertTrue(unanswered.remove(request.method()), "unexpected probe: " + request.method());
          request.reply().complete(replies.get(request.method()));
        }
      });
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(item(menu, "go.definition").isEnabled());
        assertFalse(item(menu, "go.references").isEnabled());
        assertNotNull(item(menu, "go.references").getToolTipText());
        var hover = item(menu, "go.hover");
        assertTrue(hover.isEnabled());
        hover.doClick(0);
        assertEquals(4, source.getCaretPosition());
        assertEquals(0, source.getSelectionStart());
        assertTrue(server.pending.isEmpty(), "the context command uses the reply it already has");
      });
    }

    void saveAndReportTheBuffer(Path root, Path otherTab) throws Exception {
      var opened = new CompletableFuture<Void>();
      SwingUtilities.invokeAndWait(
          () -> panel.openForDrawing(otherTab, () -> opened.complete(null)));
      opened.get(5, TimeUnit.SECONDS);

      var target = root.resolve(SITE);
      var edit = "# Café\n";
      var laterEdit = "# Later edit\n";
      var snapshot = TYPED + edit;
      var newerText = snapshot + laterEdit;
      var save = stageSiteSave(panel, source, edit);
      try {
        assertTrue(
            SiteWatchTestSupport.isOwnWrite(server.writes, root, target),
            "the watcher can recognize the write before the editor publishes it");
        SwingUtilities.invokeAndWait(() -> {
          assertTrue(server.saves.isEmpty(), "the editor has yet to publish the save");
          source.append(laterEdit);
          assertTrue(panel.selectPath(otherTab));
        });
      } finally {
        save.publish();
      }
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(
            List.of(new DocumentSave(SITE, snapshot)),
            server.saves,
            "the service received the original path and saved snapshot once");
        assertEquals(otherTab, panel.currentFile(), "save completion preserves tab selection");
        assertTrue(panel.selectPath(SITE));
        assertEquals(newerText, source.getText(), "save completion preserves later typing");
        assertTrue(panel.currentDirty(), "the later typing is unsaved");
      });
      assertArrayEquals(snapshot.getBytes(UTF_8), Files.readAllBytes(target));
      assertTrue(SiteWatchTestSupport.isOwnWrite(server.writes, root, target));
      Files.writeString(target, newerText);
      assertFalse(
          SiteWatchTestSupport.isOwnWrite(server.writes, root, target),
          "the watcher recognizes different bytes as an outside write");
    }

    private void assertText(String expected, String reason) throws Exception {
      SwingUtilities.invokeAndWait(() -> assertEquals(expected, source.getText(), reason));
    }

    private void reply(String method, Object value) throws Exception {
      // Completing the request on the EDT queues its handler ahead of the next EDT assertion.
      SwingUtilities.invokeAndWait(() -> server.reply(method, value));
    }
  }

  private static Map<String, Number> position(Number line, int character) {
    return Map.of("line", line, "character", character);
  }

  private static Map<String, Object> range(Number fromLine, int from, Number toLine, int to) {
    return Map.of("start", position(fromLine, from), "end", position(toLine, to));
  }

  private static Map<String, Object> formatEdit(Map<String, Object> range, String text) {
    return Map.of("range", range, "newText", text);
  }

  private static Map<String, Object> location(Path path, Map<String, Object> range) {
    return Map.of("uri", path.toUri().toString(), "range", range);
  }

  private static JMenuItem item(JPopupMenu menu, String id) {
    return Arrays.stream(menu.getComponents())
        .filter(JMenuItem.class::isInstance)
        .map(JMenuItem.class::cast)
        .filter(item -> id.equals(item.getClientProperty("studio.actionId")))
        .findFirst()
        .orElseThrow();
  }

  private record DocumentSave(Path file, String text) {}

  private enum SaveDispatch {
    INTERFACE_DEFAULT,
    PUBLICATION_ONLY
  }

  /// Records the editor's traffic on the EDT so replies can be delivered in a deliberate order.
  private static final class ManualLanguageReplies {
    private record DocumentEvent(String method, Path file, String text) {}

    private record Request(String method, Map<?, ?> params, CompletableFuture<Object> reply) {}

    private final List<DocumentEvent> documents = new ArrayList<>();
    private final List<DocumentSave> saves = new ArrayList<>();
    private final SavedDocumentWrites writes = SiteWatchTestSupport.trackSavedWrites();
    private final ArrayDeque<Request> pending = new ArrayDeque<>();
    private final Map<String, Integer> versions = new HashMap<>();
    private final SaveDispatch saveDispatch;
    private Consumer<Path> opened = file -> {};
    private long generation;

    ManualLanguageReplies() {
      this(SaveDispatch.INTERFACE_DEFAULT);
    }

    ManualLanguageReplies(SaveDispatch saveDispatch) {
      this.saveDispatch = saveDispatch;
    }

    LanguageServer service() {
      var fallback = new UnavailableLanguageServer();
      return (LanguageServer)
          Proxy.newProxyInstance(
              LanguageServer.class.getClassLoader(),
              new Class<?>[] {LanguageServer.class},
              (proxy, method, args) ->
                  switch (method.getName()) {
                    case "openDocument", "changeDocument", "closeDocument" -> {
                      var file = (Path) args[0];
                      documents.add(
                          new DocumentEvent(
                              method.getName(), file, args.length == 2 ? (String) args[1] : null));
                      trackVersion(method.getName(), file);
                      yield null;
                    }
                    case "publishDocumentSave" -> {
                      if (saveDispatch == SaveDispatch.INTERFACE_DEFAULT)
                        yield InvocationHandler.invokeDefault(proxy, method, args);
                      saves.add(new DocumentSave((Path) args[0], (String) args[1]));
                      yield null;
                    }
                    case "saveDocument" -> {
                      if (saveDispatch == SaveDispatch.PUBLICATION_ONLY)
                        throw new AssertionError("saveDocument registers another disk write");
                      saves.add(new DocumentSave((Path) args[0], (String) args[1]));
                      yield null;
                    }
                    case "savedDocumentWrites" -> writes;
                    case "fileVersions" -> Map.copyOf(versions);
                    case "connectionGeneration" -> generation;
                    case "request" -> {
                      if (args.length == 3)
                        assertEquals(generation, args[2], "request uses the captured connection");
                      var reply = new CompletableFuture<Object>();
                      pending.add(new Request((String) args[0], (Map<?, ?>) args[1], reply));
                      yield reply;
                    }
                    // Composed defaults must dispatch back through this service's overrides.
                    default ->
                        method.isDefault()
                            ? InvocationHandler.invokeDefault(proxy, method, args)
                            : method.invoke(fallback, args);
                  });
    }

    private void trackVersion(String method, Path file) {
      var key = file.toString();
      switch (method) {
        case "openDocument" -> {
          versions.put(key, 1);
          opened.accept(file);
        }
        case "changeDocument" -> versions.merge(key, 1, Integer::sum);
        case "closeDocument" -> versions.remove(key);
        default -> {}
      }
    }

    void restartConnection() {
      generation++;
    }

    boolean saw(String method, Path file, String text) throws Exception {
      return onEdt(() -> documents.contains(new DocumentEvent(method, file, text)));
    }

    Request takeRequest() {
      var request = pending.pollFirst();
      assertNotNull(request, "expected an editor request to the language server");
      return request;
    }

    Request awaitCompletion() throws Exception {
      SwingTestSignals.awaitState(() -> !pending.isEmpty(), "a completion request");
      var request = onEdt(this::takeRequest);
      assertEquals(COMPLETION, request.method());
      return request;
    }

    void reply(String method, Object value) {
      var request = takeRequest();
      assertEquals(method, request.method(), "language request awaiting a reply");
      request.reply().complete(value);
    }
  }
}
