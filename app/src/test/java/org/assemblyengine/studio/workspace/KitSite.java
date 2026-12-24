package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;

import java.awt.Component;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.demo.DemoSiteFixture;
import org.assemblyengine.studio.kits.FakeKitEngine;
import org.assemblyengine.studio.kits.KitEditor;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.dock.PaneSpec;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;

/// A window on a site with no extension and one `.aekit` file, checked by a stand-in engine.
final class KitSite implements AutoCloseable {
  static final Path KIT = Path.of("data/kits/wall.aekit");
  static final String TEXT = "# a wall\nstone=s wood=w\n[wall]\nleft |s.| right\n";

  final FakeKitEngine engine = new FakeKitEngine();
  final Path root;

  /// Answers to what the window asks, in place of its dialogs.
  final StandIns standIns = new StandIns();

  WorkspaceView view;

  private KitSite(Path root) {
    this.root = root;
  }

  static KitSite open(Path temporary, String kit) throws Exception {
    var directory = Files.createDirectories(temporary.resolve("kit-site"));
    FakeKitEngine.writeSite(directory, kit);
    return on(temporary, directory);
  }

  /// Opens a window on a site the test has written.
  static KitSite on(Path temporary, Path directory) throws Exception {
    var site = new KitSite(directory.toRealPath());
    var model =
        DemoSiteFixture.localWithFakeLanguage(
            site.root, site.engine.server(), DemoSite.scanFiles(site.root));
    var preferences = new StudioPreferences(temporary.resolve("state/preferences.properties"));
    site.view =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return WorkspaceView.of(model)
              .onQuit(() -> {})
              .preferences(preferences)
              .mutationRuns(new MutationRuns())
              .engine(WorkspaceEngine.none())
              .prompts(site.standIns.prompts())
              .deliveries(site.standIns.deliveries())
              .build();
        });
    // A finding asked for while the first file is still opening is dropped as a change of place.
    awaitState(
        () ->
            !site.view.loading()
                && (site.view.editorPanel().currentFile() != null
                    || !Files.exists(site.root.resolve("site.ae"))),
        "the site to open");
    return site;
  }

  String text() throws Exception {
    return Files.readString(root.resolve(KIT));
  }

  /// Opens the kit as the Site tree does.
  void openKit() throws Exception {
    edt(() -> view.kitPanes().openKit(KIT, true)).get(10, TimeUnit.SECONDS);
  }

  KitEditor openGrid() throws Exception {
    openKit();
    return grid();
  }

  KitEditor grid() throws Exception {
    awaitState(() -> !view.kitPanes().editors().isEmpty(), "the kit's grid");
    return edt(() -> view.kitPanes().editors().getFirst());
  }

  /// The tab that holds the kit's document, or null. Call it on the event thread.
  EditorPanel.Tab tab() {
    return view.editorPanel().openTabs().stream()
        .filter(tab -> tab.editor.file().equals(KIT))
        .findFirst()
        .orElse(null);
  }

  String tabText() throws Exception {
    return edt(() -> tab().editor.area().getText());
  }

  /// Waits until every painted cell is in the kit's text.
  void painted() throws Exception {
    awaitState(
        () -> tab() != null && !view.editorPanel().kitDocument(tab()).pending(),
        "the painted cells to reach the text");
  }

  /// Paints the second cell of the first row with wood.
  static void paint(KitEditor editor) throws Exception {
    edt(() -> {
      editor.chooseFill("wood");
      editor.moveTo(1, 0);
      editor.paintCell();
      return null;
    });
  }

  /// Every component of this name in the kit's pane, or null.
  Component inPane(String name) {
    return view.extensionPanes().panes().stream()
        .filter(pane -> pane.title().startsWith("Kit "))
        .map(pane -> ExtensionUiFixture.named(pane.component(), name))
        .filter(found -> found != null)
        .findFirst()
        .orElse(null);
  }

  List<String> panes() throws Exception {
    return edt(() ->
        view.extensionPanes().panes().stream()
            .map(PaneSpec::title)
            .filter(title -> title.startsWith("Kit "))
            .toList());
  }

  String status() throws Exception {
    return edt(() -> ((JLabel) ExtensionUiFixture.named(view, "statusMessage")).getText());
  }

  @Override
  public void close() {
    try {
      SwingUtilities.invokeAndWait(view::dispose);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(interrupted);
    } catch (InvocationTargetException failure) {
      throw new IllegalStateException(failure.getCause());
    }
  }
}
