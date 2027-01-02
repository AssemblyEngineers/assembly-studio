package org.assemblyengine.studio.workspace.worldchange;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.LinkSite;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.WorldInspect;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.CommandFormReads;
import org.assemblyengine.studio.workspace.command.CommandTarget;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.assemblyengine.studio.workspace.site.WorkspaceProblems;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A world's store also holds files the engine keeps for itself. The engine makes this world and
/// its plan, since a store written by hand holds only what its writer thought of.
class EngineWorldReviewTest {
  @TempDir Path temp;

  @Test
  void aPlanTheEngineSavedInANewWorldCanBeRehearsedAndApplied() throws Exception {
    var pinned = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(pinned), "pinned runtime not present at " + pinned);
    // Tests that share an engine get a folder of links to the installed one. A review refuses an
    // engine behind links, so this takes the installed one.
    var ae = pinned.resolveSibling("lib").toRealPath().resolveSibling("ae");
    var dir = temp.toRealPath();
    var root = newWorld(ae, dir);
    assertFalse(Files.exists(root.resolve(".ae-world/ownership")));
    var plan = plan(ae, root);
    assertTrue(Files.isRegularFile(root.resolve(".ae-world/ownership/lock")));

    var panel = openApply(ae, root, servers(dir, root), plan);
    try {
      var submit = (JButton) named(panel, "mutationSubmit");
      var summary = (JTextComponent) named(panel, "mutationSummary");
      // The summary says why a review is refused, so it ends the wait as well.
      awaitState(
          () -> submit.isEnabled() || summary.isVisible(), "the review is prepared or refused", 60);
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(submit.isVisible() && submit.isEnabled(), summary.getText());
        var dryRun = (JButton) named(panel, "mutationDryRun");
        assertTrue(dryRun.isVisible() && dryRun.isEnabled(), summary.getText());
      });
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  /// A new world with one design element. An offline engine can't fetch, so the snapshot and the
  /// registry are put where a fetch leaves them.
  private static Path newWorld(Path ae, Path dir) throws Exception {
    var root = Files.createDirectory(dir.resolve("world"));
    run(
        ae,
        root,
        "world",
        "create",
        "review",
        "--assembly",
        "first",
        "--dimension",
        "minecraft:overworld",
        "--min",
        "0,-64,0",
        "--max",
        "15,319,15");
    input(root.resolve(".ae-world/snapshots"), LinkSite.SNAPSHOT);
    input(root.resolve(".ae-world/registry"), LinkSite.REGISTRY);
    Files.writeString(
        root.resolve("first/design.ae"),
        "cells marker { box = { min = [3, 0, 1] max = [3, 0, 1] } block = \"minecraft:stone\" }\n");
    return root;
  }

  private static void input(Path folder, String digest) throws IOException {
    var name = digest + ".json";
    Files.createDirectories(folder);
    try (var bytes = LinkSite.class.getResourceAsStream("/stale-chain/" + name)) {
      assertTrue(bytes != null, name);
      Files.copy(bytes, folder.resolve(name));
    }
  }

  /// Saves a plan and returns its ID.
  private static String plan(Path ae, Path root) throws Exception {
    run(
        ae,
        root,
        "plan",
        "--assembly",
        "first",
        "--snapshot",
        LinkSite.SNAPSHOT,
        "--registry",
        LinkSite.REGISTRY);
    try (var plans = Files.list(root.resolve(".ae-world/plans"))) {
      var saved = plans.map(path -> path.getFileName().toString()).toList();
      assertEquals(1, saved.size(), saved.toString());
      return saved.getFirst();
    }
  }

  /// A servers file outside the world, naming a sandbox server that nothing runs.
  private static Path servers(Path dir, Path root) throws IOException {
    var file = dir.resolve("servers.json");
    Files.writeString(
        file,
        "{\"sandbox\":{\"key\":\"fixture-only\",\"port\":1,\"sandbox\":true,\"sites\":[\""
            + root
            + "\"]}}");
    return file;
  }

  /// Opens the Apply review as the window does: the site's saved files are read for the form, and
  /// the review starts from what they offer.
  private static MutationPanel openApply(Path ae, Path root, Path servers, String plan)
      throws Exception {
    var engine = new Engine(ae);
    var world =
        assertInstanceOf(WorldInspection.World.class, new WorldInspect().read(engine, root));
    var site = DemoSite.openWorld(world);
    var preferences = new StudioPreferences(root.resolveSibling("preferences/studio.properties"));
    preferences.setServerSelection(servers, "sandbox");
    var panel = new MutationPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      panel[0] =
          new MutationPanel(
              root,
              new MutationRuns(),
              MutationReview.Mode.APPLY,
              WorkspaceEngine.fixed(engine),
              MutationReview::capture);
      var problems = new WorkspaceProblems(new JPanel(), new StatusBar(), () -> false);
      var reads = CommandFormReads.forSite(site, preferences, null, false, problems);
      reads.request(
          CommandForm.APPLY,
          new CommandTarget(new SiteScope(site), plan, null),
          selection -> {
            panel[0].openSelection(selection);
            reads.close();
          });
    });
    return panel[0];
  }

  private static void run(Path ae, Path directory, String... arguments) throws Exception {
    var command = new ArrayList<>(List.of(ae.toString()));
    command.addAll(List.of(arguments));
    var output = Files.createTempFile(directory.getParent(), "engine", ".log");
    var process =
        new ProcessBuilder(command)
            .directory(directory.toFile())
            .redirectErrorStream(true)
            .redirectOutput(output.toFile())
            .start();
    var finished = process.waitFor(2, TimeUnit.MINUTES);
    if (!finished) process.destroyForcibly();
    var said = Files.readString(output, StandardCharsets.UTF_8);
    assertTrue(finished, said);
    assertEquals(0, process.exitValue(), said);
  }

  private static Component named(MutationPanel panel, String name) {
    var found = named((Container) panel, name);
    return found != null ? found : panel.button(name);
  }

  private static Component named(Container root, String name) {
    for (Component child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container container) {
        var found = named(container, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
