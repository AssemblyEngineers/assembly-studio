package org.assemblyengine.studio.workspace.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The one order of open files that the strip, the saved state and next-tab share. Swing notifies
/// selection listeners in the middle of a removal or a move, so these tests look at the model from
/// inside those notifications.
class OpenFilesTest {
  private static final Path A = Path.of("a.ae");
  private static final Path B = Path.of("b.ae");
  private static final Path C = Path.of("c.ae");
  private static final String TEXT = "# text\n";

  @TempDir Path root;

  private EditorPanel panel;

  @AfterEach
  void close() throws Exception {
    if (panel != null) SwingUtilities.invokeAndWait(panel::dispose);
  }

  @Test
  void onlyServedDocumentsSupplyGuardedBuffers() throws Exception {
    open(A);
    var unrelated = Path.of("data/example.ae");
    Files.createDirectories(root.resolve("data"));
    Files.writeString(root.resolve(unrelated), TEXT);
    var settled = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(
        () -> panel.openAsText(unrelated, 1, 1, () -> settled.complete(null)));
    settled.get(5, TimeUnit.SECONDS);
    assertTrue(edt(this::files).contains(unrelated));
    assertEquals(List.of("a.ae"), List.copyOf(panel.solveBuffers().keySet()));
    assertEquals(1L, panel.solveBuffers().get("a.ae").version());
    Files.writeString(root.resolve(B), TEXT);
    var opened = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> panel.openForDrawing(B, () -> opened.complete(null)));
    opened.get(5, TimeUnit.SECONDS);
    assertThrows(IllegalStateException.class, panel::solveBuffers);
  }

  @Test
  void anAssemblyNamedDataSuppliesItsHeaderAndDesignBuffers() throws Exception {
    root = root.toRealPath();
    Files.createDirectory(root.resolve("data"));
    Files.createDirectory(root.resolve(".ae-world"));
    Files.writeString(root.resolve(WorldFormat.FORMAT), WorldFormat.newDeclaration("hall", "data"));
    Files.writeString(root.resolve("world.ae"), "world hall {}");
    var header = Path.of("data/assembly.ae");
    var design = Path.of("data/front.ae");
    Files.writeString(root.resolve(header), "assembly data {}");
    Files.writeString(root.resolve(design), TEXT);
    var point = new WorldInspection.Point(0, 0, 0);
    var assembly = new WorldInspection.Assembly("data", "minecraft:overworld", point, point);
    var world = new WorldInspection.World(WorldFormat.read(root, "hall", "data"), assembly, null);
    var site = DemoSite.openWorld(world);
    var before = site.discoverDesignFiles();
    var other = Path.of("data/other.ae");
    Files.writeString(root.resolve(other), TEXT);
    open(site, header, design, other);
    site.publishDesignFiles(before);
    assertTrue(site.designFiles().contains(other));
    assertTrue(panel.solveBuffers().containsKey("data/other.ae"));
    Files.delete(root.resolve(other));
    site.publishDesignFiles(site.discoverDesignFiles());
    assertFalse(site.designFiles().contains(other));
    assertEquals(Set.of("data/assembly.ae", "data/front.ae"), panel.solveBuffers().keySet());
  }

  @Test
  void aSelectionListenerFiredByARemovalNoLongerSeesTheRemovedFile() throws Exception {
    open(A, B, C);
    var seen = new ArrayList<String>();
    edt(() -> {
      assertTrue(panel.selectPath(B));
      var removed = panel.current();
      ((FileTabs) panel.paneHeader()).addChangeListener(event -> seen.add(observe(removed)));
      panel.removeTab(removed);
      var other = panel.openTabs().getFirst();
      assertTrue(panel.selectPath(C));
      ((FileTabs) panel.paneHeader()).addChangeListener(event -> seen.add(observe(other)));
      panel.removeTab(other);
      return null;
    });
    assertFalse(seen.isEmpty(), "removing the selected file notifies selection listeners");
    for (var observation : seen) assertEquals("gone, strip and model agree", observation);
    assertEquals(List.of(C), edt(this::files));
  }

  @Test
  void movingAFilePublishesNoSelectionChange() throws Exception {
    open(A, B, C);
    var published = new ArrayList<Path>();
    var places = new int[1];
    edt(() -> {
      assertTrue(panel.selectPath(B));
      var editor = panel.selectedEditor();
      long generation = panel.selectionGeneration();
      panel.onSelectedFileChanged(published::add);
      published.clear();
      panel.onPlaceChanged(() -> places[0]++);
      // The strip may select a neighbour for a moment while the page is out; the panel must not
      // publish it.
      assertTrue(panel.moveTab(1, 0));
      assertTrue(panel.moveTab(0, 2));
      assertEquals(List.of(A, C, B), files());
      assertSame(editor, panel.selectedEditor());
      assertEquals(generation, panel.selectionGeneration());
      return null;
    });
    assertEquals(List.of(), published);
    assertEquals(0, places[0]);
  }

  @Test
  void softWrapReachesAFileAWorkspaceEditDetached() throws Exception {
    open(A, B);
    var detached = edt(() -> panel.openTabs().getFirst().editor);
    assertEquals(A, detached.file());
    var result = new CompletableFuture<WorkspaceEditApplier.Outcome>();
    var removal =
        new WorkspaceEdit.LocalFile(root.resolve(A).toUri().toString(), 1L, TEXT, TEXT, null);
    edt(() -> {
      panel.applyWorkspaceEdit(new WorkspaceEdit(List.of(removal)), "Remove a", result::complete);
      return null;
    });
    var outcome = result.get(5, TimeUnit.SECONDS);
    assertInstanceOf(WorkspaceEditApplier.Applied.class, outcome, outcome::toString);
    assertFalse(Files.exists(root.resolve(A)));
    edt(() -> {
      assertEquals(List.of(B), files());
      assertFalse(detached.area().getLineWrap());
      panel.setSoftWrap(true);
      assertTrue(detached.area().getLineWrap(), "a detached file follows soft wrap");
      assertTrue(panel.selectedEditor().area().getLineWrap());
      return null;
    });
  }

  private String observe(EditorPanel.Tab removed) {
    boolean gone = !panel.hasOpenTab(removed) && !panel.openTabs().contains(removed);
    boolean agree = panel.openTabs().size() == ((FileTabs) panel.paneHeader()).getTabCount();
    return (gone ? "gone" : "still open") + ", " + (agree ? "strip and model agree" : "differ");
  }

  private List<Path> files() {
    return panel.openTabs().stream().map(tab -> tab.editor.file()).toList();
  }

  private void open(Path... files) throws Exception {
    root = root.toRealPath();
    Files.writeString(root.resolve("site.ae"), "site sample {}\n");
    for (var file : files) Files.writeString(root.resolve(file), TEXT);
    open(DemoSite.openLocal(root), files);
  }

  private void open(DemoSite site, Path... files) throws Exception {
    var operations = new SessionOperations();
    panel =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return new EditorPanel(site, ignored -> {}, ignored -> null, operations, server(files));
        });
    for (var file : files) {
      var opened = new CompletableFuture<Void>();
      SwingUtilities.invokeAndWait(() -> panel.openForDrawing(file, () -> opened.complete(null)));
      opened.get(5, TimeUnit.SECONDS);
    }
    var idle = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> operations.whenIdle(() -> idle.complete(null)));
    idle.get(5, TimeUnit.SECONDS);
  }

  /// Gives every open file a version, as a workspace edit needs to name it.
  private static LanguageServer server(Path... files) {
    var versions = new HashMap<String, Integer>();
    for (var file : files) versions.put(file.toString(), 1);
    var fixed = Map.copyOf(versions);
    var fallback = new UnavailableLanguageServer();
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                method.getName().equals("fileVersions") ? fixed : method.invoke(fallback, args));
  }

  private static <T> T edt(Callable<T> action) throws Exception {
    var task = new FutureTask<>(action);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }
}
