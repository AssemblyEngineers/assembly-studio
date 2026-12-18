package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.engine.EngineTestHooks;
import org.assemblyengine.studio.workspace.engine.LanguageConnectionPanel;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The engine connection dialog a site window opens with Change world snapshot…, while the site
/// keeps a snapshot the user chose and once it follows the newest fetch.
class EngineConnectionScreenshotTest {
  private static final String OLD = "1".repeat(64);
  private static final String NEW = "2".repeat(64);
  private static final String REGISTRY = "4".repeat(64);

  @TempDir Path temp;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aChosenSnapshotAndOneThatFollowsTheNewestFetch(Theme theme) throws Exception {
    var site = Files.createDirectories(temp.resolve("harbor")).toRealPath();
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    store(site, "snapshots", OLD, 1_795_000_000L);
    store(site, "snapshots", NEW, 1_796_000_000L);
    store(site, "registry", REGISTRY, 1_795_000_000L);
    var preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    preferences.setSiteTrust(site, true);
    preferences.setSiteContext(site, OLD, REGISTRY);
    var installed =
        StandInServe.install(
            preferences.runtimesDirectory().resolve("one"), temp, temp.resolve("received.jsonl"));
    var local = DemoSite.openLocal(site);
    var view =
        onEdt(() -> {
          StudioTheme.install(theme);
          var runs = new MutationRuns();
          return WorkspaceView.of(local)
              .preferences(preferences)
              .mutationRuns(runs)
              .startups((path, session, stored, engines, parent, report) ->
                  EngineTestHooks.startup(
                      path,
                      session,
                      stored,
                      engines,
                      (asked, reply) -> fail("a trusted site is not asked"),
                      Runnable::run,
                      SwingUtilities::invokeLater,
                      report))
              .engine(WorkspaceEngine.fixed(installed))
              .build();
        });
    LanguageConnectionPanel panel = null;
    try {
      await(() -> snapshot(local).equals(OLD));
      panel = onEdt(view::engineConnection);
      var shown = panel;
      await(() -> onEdt(() -> text(shown).contains("chosen for this site")));
      SwingUtilities.invokeAndWait(() -> {
        var chooser = combo(shown, "World snapshot");
        for (int i = 0; i < chooser.getItemCount(); i++)
          if (chooser.getItemAt(i).toString().equals("Follow the newest fetch"))
            chooser.setSelectedIndex(i);
        assertEquals("Follow the newest fetch", chooser.getSelectedItem().toString());
      });
      ReviewScreenshotTest.shoot("engine-connection-chosen", theme, shown, size(shown));

      SwingUtilities.invokeAndWait(() -> button(shown, "Use selected files").doClick());
      await(() -> snapshot(local).equals(NEW));
      await(() -> onEdt(() -> text(shown).contains("follows the newest fetch")));
      var status = onEdt(() -> text(shown));
      assertTrue(status.contains("Block list chosen for this site."), status);
      ReviewScreenshotTest.shoot("engine-connection-following", theme, shown, size(shown));
    } finally {
      var opened = panel;
      SwingUtilities.invokeAndWait(() -> {
        if (opened != null) EngineTestHooks.close(opened);
        view.dispose();
      });
    }
  }

  private static Dimension size(Component panel) {
    return onEdt(() -> {
      var width = org.assemblyengine.studio.ui.DialogScaffold.Width.COMPACT.pixels();
      panel.setSize(width, 2000);
      panel.doLayout();
      return new Dimension(width, panel.getPreferredSize().height);
    });
  }

  private static String snapshot(DemoSite local) {
    return local
        .lsp()
        .context()
        .map(context -> context.snapshot() == null ? "" : context.snapshot().selector())
        .orElse("");
  }

  private static void store(Path site, String folder, String digest, long seconds)
      throws Exception {
    var file =
        Files.createDirectories(site.resolve(".ae").resolve(folder)).resolve(digest + ".json");
    Files.writeString(file, "{}");
    Files.setLastModifiedTime(file, FileTime.fromMillis(seconds * 1000));
  }

  private static String text(Component root) {
    var text = new StringBuilder();
    if (root instanceof JTextComponent field && root.isVisible()) text.append(field.getText());
    if (root instanceof Container container)
      for (var child : container.getComponents()) text.append(' ').append(text(child));
    return text.toString();
  }

  @SuppressWarnings("unchecked")
  private static JComboBox<Object> combo(Component root, String name) {
    if (root instanceof JComboBox<?> box
        && name.equals(box.getAccessibleContext().getAccessibleName()))
      return (JComboBox<Object>) box;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = combo(child, name);
        if (found != null) return found;
      }
    return null;
  }

  private static JButton button(Component root, String label) {
    if (root instanceof JButton button && label.equals(button.getText())) return button;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = button(child, label);
        if (found != null) return found;
      }
    return null;
  }

  private static <T> T onEdt(java.util.function.Supplier<T> read) {
    var result = new AtomicReference<T>();
    try {
      SwingUtilities.invokeAndWait(() -> result.set(read.get()));
    } catch (Exception failure) {
      throw new IllegalStateException(failure);
    }
    return result.get();
  }

  private static void await(BooleanSupplier condition) throws InterruptedException {
    long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
    while (!condition.getAsBoolean()) {
      if (System.nanoTime() > deadline) fail("Timed out waiting");
      Thread.sleep(20);
    }
  }
}
