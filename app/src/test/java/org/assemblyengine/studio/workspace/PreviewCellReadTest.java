package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSiteFixture;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.BoundElementCells;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.LanguageServer.ElementCells;
import org.assemblyengine.studio.lsp.LanguageServer.Run;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.findings.FindingsTestHooks;
import org.assemblyengine.studio.workspace.preview.PreviewData;
import org.assemblyengine.studio.workspace.preview.PreviewTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PreviewCellReadTest {
  private static final String FIRST = "pier_0";
  private static final Run RUN = new Run(58, 0, 0, 1, "write", "minecraft:stone");
  private static final Diagnostic CONFLICT =
      new Diagnostic(
          "piers.ae",
          0,
          0,
          1,
          1,
          SchematicView.CONFLICT_CODE,
          FIRST,
          "",
          "Cells of element " + FIRST + " conflict with another element.");

  @TempDir Path temporary;

  @Test
  void anOrdinaryFindingDoesNotReadEveryElementsCells() throws Exception {
    var language = new Site(1024);
    language.findings =
        List.of(new Diagnostic("piers.ae", 0, 0, 1, 1, "AE5001", FIRST, "", "Unknown block."));
    var preview = onEdt(() -> new PreviewData(language.server(), false));
    SwingUtilities.invokeAndWait(preview::refresh);
    assertEquals(List.of(), onEdt(() -> List.copyOf(language.binding.asked)));
    assertEquals(1024, onEdt(() -> PreviewTestHooks.snapshot(preview).elements().size()));
  }

  @Test
  void repliesPaceTheScanAndEditingRetiresItBeforeTheNextCompile() throws Exception {
    var language = new Site(1024);
    var original = language.binding;
    var preview = onEdt(() -> new PreviewData(language.server(), false));
    awaitState(() -> original.asked.size() == 1, "first cell request");
    SwingUtilities.invokeAndWait(() -> {
      preview.refresh();
      preview.refresh();
      assertEquals(List.of(FIRST), original.names());
      original.asked.getFirst().answer(RUN);
    });
    awaitState(() -> original.asked.size() == 2, "second cell request");
    SwingUtilities.invokeAndWait(() -> {
      language.checking = true;
      preview.refresh();
      assertTrue(original.asked.getLast().reply().isCancelled());
      assertFalse(original.asked.getLast().answer(RUN));
      language.replace(2);
      language.checking = false;
      preview.refresh();
    });
    awaitState(() -> language.binding.asked.size() == 1, "replacement cell request");
    SwingUtilities.invokeAndWait(() -> language.binding.asked.getFirst().answer(RUN));
    awaitState(() -> language.binding.asked.size() == 2, "second replacement cell request");
    SwingUtilities.invokeAndWait(() -> language.binding.asked.getLast().answer(RUN));
    awaitState(
        () -> PreviewTestHooks.conflictResult(preview, FIRST).equals("SHOWN"),
        "conflict from the replacement binding");
    assertEquals(List.of(FIRST, "pier_1"), onEdt(() -> language.binding.names()));
    assertEquals(List.of(FIRST, "pier_1"), onEdt(original::names));
    SwingUtilities.invokeAndWait(() -> {
      language.replace(3);
      preview.refresh();
      assertEquals("PENDING", PreviewTestHooks.conflictResult(preview, FIRST));
      assertTrue(PreviewTestHooks.conflictRuns(preview, FIRST).isEmpty());
      preview.close();
    });
  }

  @Test
  void replacementAndCloseDropOutstandingWorkAndNeverPublishLateReplies() throws Exception {
    var language = new Site(3);
    var original = language.binding;
    var preview = onEdt(() -> new PreviewData(language.server(), false));
    awaitState(() -> original.asked.size() == 1, "initial cell request");
    SwingUtilities.invokeAndWait(() -> {
      original.asked.getFirst().answer(RUN);
      language.replace(3);
      preview.refresh();
    });
    awaitState(() -> language.binding.asked.size() == 1, "new connection cell request");
    SwingUtilities.invokeAndWait(() -> {
      preview.close();
      assertTrue(language.binding.asked.getFirst().reply().isCancelled());
      assertFalse(language.binding.asked.getFirst().answer(RUN));
    });
    assertEquals(List.of(FIRST), onEdt(original::names));
    assertEquals(List.of(FIRST), onEdt(() -> language.binding.names()));
    assertTrue(onEdt(() -> PreviewTestHooks.snapshot(preview).cells().isEmpty()));
  }

  @Test
  void showConflictDistinguishesPendingFailureAndASuccessfulEmptyRead() throws Exception {
    var language = new Site(2);
    var view = open(language);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      var binding = language.binding;
      awaitState(() -> binding.asked.size() == 1, "initial cell request");
      SwingUtilities.invokeAndWait(() -> {
        showFirstFinding(view);
        assertTrue(view.statusBar().message().contains("Try Show in view again"));
        assertFalse(view.statusBar().hasAction("engine.settings"));
        binding.asked.getFirst().reply().completeExceptionally(new IOException("timeout"));
      });
      awaitState(
          () -> PreviewTestHooks.conflictReadFailed(view.previewData()),
          "the refused conflict read");
      var originalRetry = onEdt(() -> PreviewTestHooks.conflictRetry(view.previewData()));
      SwingUtilities.invokeAndWait(() -> {
        showFirstFinding(view);
        view.previewData().refresh();
        assertEquals(List.of(FIRST), binding.names());
        assertFalse(view.statusBar().hasAction("engine.settings"));
        assertTrue(view.statusBar().hasAction("status.retry"));
        assertEquals(
            "Studio couldn’t read the cells for this conflict.", view.statusBar().message());
        view.statusBar().runAction("status.retry");
        assertTrue(view.statusBar().message().contains("Try Show in view again"));
      });
      awaitState(() -> binding.asked.size() == 2, "retried cell request");
      SwingUtilities.invokeAndWait(() -> binding.asked.getLast().answer(RUN));
      awaitState(() -> binding.asked.size() == 3, "second cell request on retry");
      SwingUtilities.invokeAndWait(
          () -> binding.asked.getLast().answer(new Run(58, 1, 0, 1, "write", "minecraft:stone")));
      awaitState(
          () -> PreviewTestHooks.conflictResult(view.previewData(), FIRST).equals("NO_OVERLAP"),
          "a completed inspection with no overlapping cells");
      SwingUtilities.invokeAndWait(() -> {
        showFirstFinding(view);
        assertEquals(
            "Studio found no overlapping cells in the checked design.", view.statusBar().message());
        assertFalse(view.statusBar().hasAction("status.retry"));
        language.replace(2);
        view.previewData().refresh();
        assertFalse(originalRetry.getAsBoolean(), "a retry cannot target a newer binding");
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aNewReadTakesEarlierConflictCellsOutOfTheView() throws Exception {
    var language = new Site(2);
    var view = open(language);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      var binding = language.binding;
      awaitState(() -> binding.asked.size() == 1, "first request");
      var originalMode = onEdt(() -> view.view3dPane().mode());
      SwingUtilities.invokeAndWait(() -> {
        showFirstFinding(view);
        binding.asked.getFirst().answer(RUN);
      });
      awaitState(() -> binding.asked.size() == 2, "second request");
      SwingUtilities.invokeAndWait(() -> binding.asked.getLast().answer(RUN));
      awaitState(
          () -> PreviewTestHooks.conflictResult(view.previewData(), FIRST).equals("SHOWN"),
          "the completed inspection");
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(originalMode, view.view3dPane().mode());
        assertFalse(conflictVisible(view));
        showFirstFinding(view);
      });
      awaitState(() -> conflictVisible(view), "the explicitly revealed overlap in Top");
      SwingUtilities.invokeAndWait(() -> {
        language.replace(2);
        view.previewData().refresh();
        assertFalse(conflictVisible(view));
        assertEquals("PENDING", PreviewTestHooks.conflictResult(view.previewData(), FIRST));
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void showFirstFinding(WorkspaceView view) {
    var findings = view.allFindings();
    assertTrue(findings.select(FindingsTestHooks.live(findings).getFirst()));
    view.run("scene.show-finding");
  }

  private static boolean conflictVisible(WorkspaceView view) {
    return view.previewSlice().visible().stream()
        .anyMatch(mark -> mark.role() == SchematicView.Role.CONFLICT);
  }

  private WorkspaceView open(Site language) throws Exception {
    var root = Files.createDirectory(temporary.resolve("site"));
    Files.writeString(root.resolve("site.ae"), "site sample {}\n");
    Files.writeString(root.resolve("piers.ae"), "# Design\n");
    var model =
        DemoSiteFixture.localWithFakeLanguage(
            root, language.server(), List.of(Path.of("site.ae"), Path.of("piers.ae")));
    var preferences = new StudioPreferences(temporary.resolve("preferences.properties"));
    return onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      return WorkspaceView.of(model).changeTheme(theme -> {}).preferences(preferences).build();
    });
  }

  private static final class Site {
    private Binding binding;
    private boolean checking;
    private List<Diagnostic> findings = List.of(CONFLICT);

    Site(int count) {
      binding = new Binding(count);
    }

    void replace(int count) {
      binding.current = false;
      binding = new Binding(count);
    }

    LanguageServer server() {
      var empty = new UnavailableLanguageServer();
      return (LanguageServer)
          Proxy.newProxyInstance(
              LanguageServer.class.getClassLoader(),
              new Class<?>[] {LanguageServer.class},
              (proxy, method, args) ->
                  switch (method.getName()) {
                    case "state" -> LanguageServer.State.PAUSED;
                    case "checkingDesign" -> checking;
                    case "boundElementCells" -> Optional.of(binding);
                    case "elements", "shownElements" -> binding.elements;
                    case "diagnostics" -> findings;
                    case "elementCells" -> throw new AssertionError("Foreground cell request");
                    default -> method.invoke(empty, args);
                  });
    }
  }

  private record Request(String name, CompletableFuture<Optional<ElementCells>> reply) {
    boolean answer(Run run) {
      return reply.complete(Optional.of(new ElementCells(name, Map.of(), List.of(run))));
    }
  }

  private static final class Binding implements BoundElementCells {
    private final List<Element> elements;
    private final List<Request> asked = new ArrayList<>();
    private boolean current = true;

    Binding(int count) {
      elements =
          IntStream.range(0, count)
              .mapToObj(i -> new Element("pier_" + i, "cells", "built-in", "piers.ae", i, i, null))
              .toList();
    }

    List<String> names() {
      return asked.stream().map(Request::name).toList();
    }

    @Override
    public List<Element> elements() {
      return elements;
    }

    @Override
    public boolean current() {
      return current;
    }

    @Override
    public CompletableFuture<Optional<ElementCells>> read(String element) {
      var request = new Request(element, new CompletableFuture<>());
      asked.add(request);
      return request.reply();
    }
  }
}
