package org.assemblyengine.studio.workspace.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.RenderBatch;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.workspace.SwingTestSignals;
import org.assemblyengine.studio.workspace.command.CommandConfirmation;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandFixture;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.site.SiteMemory;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FetchWorldPanelTest {
  @TempDir Path temp;
  // A servers file is machine-local and never in the site, so it has a folder of its own.
  @TempDir Path machine;

  private String failureMessage(String command, String terminal) {
    String json =
        "{\"event\":\"started\",\"command\":\"fetch "
            + command
            + "\",\"server\":\"main\"}\n"
            + terminal
            + "\n";
    var invocation =
        new Invocation(
            Path.of("/ae"),
            Path.of("/site"),
            List.of("--json", "fetch", command, "--servers", "/servers.json", "--server", "main"));
    var report =
        new CommandReport(
            "",
            json,
            "",
            org.assemblyengine.studio.cli.ProcessRunner.Lifecycle.notLaunched(),
            CommandReport.Fetch.NOT_STORED);
    return CommandTestHooks.fetchFailure(
        new RenderBatch.Result(
            List.of(new RenderBatch.Child(invocation, RenderBatch.Status.STOPPED, report)),
            false,
            false),
        digest -> false);
  }

  @Test
  void worldTileProgressKeepsTheServerFailureAdvice() throws Exception {
    var site = temp.toRealPath();
    Files.writeString(
        Files.createDirectory(site.resolve(".ae-world")).resolve("format.json"),
        "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    var point = new WorldInspection.Point(0, 0, 0);
    var world =
        new WorldInspection.World(
            WorldFormat.read(site, "hall", "bay"),
            new WorldInspection.Assembly("bay", "minecraft:overworld", point, point),
            null);
    var invocation =
        new Invocation(
                Path.of("/ae"),
                site,
                List.of(
                    "--json",
                    "fetch",
                    "snapshot",
                    "--servers",
                    "/servers.json",
                    "--server",
                    "main"))
            .inWorld(world);
    var events =
        """
        {"event":"started","command":"fetch snapshot","server":"main"}
        {"event":"progress","done":1,"total":2,"path":".ae-world/snapshots/%s.json","reused":false}
        {"event":"failed","fault":{"kind":"io","message":"unavailable","path":"http://127.0.0.1:9/v1/info"}}
        """
            .formatted("a".repeat(64));
    var report =
        new CommandReport(
            "",
            events,
            "",
            org.assemblyengine.studio.cli.ProcessRunner.Lifecycle.notLaunched(),
            CommandReport.Fetch.NOT_STORED);
    var batch =
        new RenderBatch.Result(
            List.of(new RenderBatch.Child(invocation, RenderBatch.Status.STOPPED, report)),
            false,
            false);
    assertTrue(CommandTestHooks.fetchFailure(batch, digest -> false).contains("127.0.0.1:9"));
  }

  @Test
  void fetchFailuresUseStructuredFieldsRatherThanEngineSentences() {
    String expected =
        "Couldn’t reach or get a response from the server main at 127.0.0.1:9 while getting server"
            + " information. Check that the server is running and its address in your servers file,"
            + " then retry. Open the raw result for details.";
    for (String detail :
        List.of(
            "ConnectException",
            "HttpConnectTimeoutException",
            "UnknownHostException",
            "HTTP 500")) {
      String terminal =
          "{\"event\":\"failed\",\"fault\":{\"kind\":\"io\",\"message\":\"requesting the server"
              + " failed: "
              + detail
              + "\",\"path\":\"http://127.0.0.1:9/v1/info\"}}";
      assertEquals(expected, failureMessage("snapshot", terminal));
    }
    assertEquals(
        "The block list fetch was refused by server main. Check the server credentials in your"
            + " servers file. Open the raw result for details.",
        failureMessage(
            "registry",
            "{\"event\":\"refused\",\"findings\":[{\"code\":\"AE6001\",\"cause\":\"unauthorized\",\"message\":\"Unauthorized\"}]}"));
    assertEquals(
        "The world snapshot fetch stopped for server main. Check the server and your servers file,"
            + " then try again. Open the raw result for details.",
        failureMessage(
            "snapshot",
            "{\"event\":\"failed\",\"fault\":{\"kind\":\"io\",\"message\":\"disk"
                + " error\",\"path\":\"/tmp/file\"}}"));
  }

  /// The snapshot was stored before the server refused the block list, and the line says so.
  @Test
  void aBlockListFailureKeepsTheSnapshotTheFetchSaved() {
    var snapshot =
        new Invocation(
            Path.of("/ae"),
            Path.of("/site"),
            List.of(
                "--json", "fetch", "snapshot", "--servers", "/servers.json", "--server", "main"));
    var registry =
        new Invocation(
            Path.of("/ae"),
            Path.of("/site"),
            List.of(
                "--json", "fetch", "registry", "--servers", "/servers.json", "--server", "main"));
    var lifecycle = org.assemblyengine.studio.cli.ProcessRunner.Lifecycle.notLaunched();
    var path = ".ae/manifests/" + "3".repeat(64) + ".json";
    var refused =
        "{\"event\":\"started\",\"command\":\"fetch registry\",\"server\":\"main\"}\n"
            + "{\"event\":\"refused\",\"findings\":[{\"code\":\"AE6001\",\"cause\":\"unauthorized\",\"message\":\"Unauthorized\"}]}\n";
    var batch =
        new RenderBatch.Result(
            List.of(
                new RenderBatch.Child(
                    snapshot,
                    RenderBatch.Status.RENDERED,
                    new CommandReport("", "", "", lifecycle, CommandReport.Fetch.stored(path))),
                new RenderBatch.Child(
                    registry,
                    RenderBatch.Status.STOPPED,
                    new CommandReport("", refused, "", lifecycle, CommandReport.Fetch.NOT_STORED))),
            false,
            false);
    // What was saved comes before the pointer to the raw result, and the site is said to use the
    // snapshot only when it does: one nobody trusted, or with no engine running, uses none.
    assertEquals(
        "The block list fetch was refused by server main. Check the server credentials in your"
            + " servers file. The world snapshot was saved. Open the raw result for details.",
        CommandTestHooks.fetchFailure(batch, digest -> false));
    assertEquals(
        "The block list fetch was refused by server main. Check the server credentials in your"
            + " servers file. The world snapshot was saved and the site uses it. Open the raw"
            + " result for details.",
        CommandTestHooks.fetchFailure(batch, "3".repeat(64)::equals));
    assertEquals(
        "Fetch cancelled. The world snapshot was saved and the site uses it. Open the raw result"
            + " for details.",
        CommandTestHooks.fetchFailure(
            new RenderBatch.Result(batch.children(), true, false), digest -> true));
  }

  @org.junit.jupiter.api.BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  private CommandDefaults defaults(SiteState.Region region) {
    var config = machine.resolve("servers.json");
    return new CommandFixture(temp)
        .servers(config, List.of("alpha", "main"), "main")
        .regions(
            region, Map.of("north", new SiteState.Region("minecraft:overworld", 0, -10, 10, 10)))
        .build();
  }

  private static LocalCommandRuns.BatchRun succeeding(List<Invocation> frozen) {
    return new LocalCommandRuns.BatchRun() {
      public List<Invocation> invocations() {
        return frozen;
      }

      public RenderBatch.Result run(LocalCommandRuns.Entry progress) {
        return new RenderBatch.Result(
            frozen.stream()
                .map(invocation ->
                    new RenderBatch.Child(
                        invocation,
                        RenderBatch.Status.RENDERED,
                        new CommandReport("Stored", "", "")))
                .toList(),
            false,
            false);
      }

      public void cancel() {}
    };
  }

  @Test
  void startsFromTheSiteRegionAndServerAndShowsBothCommands() throws Exception {
    var batches = new ArrayList<List<Invocation>>();
    var panel = new AtomicReference<FetchWorldPanel>();
    var owner = new LocalCommandRuns();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      panel.set(
          new FetchWorldPanel(
              temp,
              null,
              () -> {},
              frozen -> {
                batches.add(frozen);
                return succeeding(frozen);
              }));
      var p = LocalCommandPanel.withOwner(panel.get(), owner);
      LocalCommandPanel.withEngine(
          p, WorkspaceEngine.fixed(new Engine(temp.resolve("ae").toAbsolutePath())));
      LocalCommandPanel.withDefaults(
          p, defaults(new SiteState.Region("minecraft:overworld", 0, 0, 100, 100)));
      assertEquals(machine.resolve("servers.json").toString(), text(p, "fetchWorldConfiguration"));
      assertEquals("main", text(p, "fetchWorldServer"));
      assertEquals("minecraft:overworld", text(p, "fetchWorldDimension"));
      assertEquals("0", text(p, "fetchWorldCx"));
      assertEquals("100", text(p, "fetchWorldCountX"));
      var expected =
          org.assemblyengine.studio.cli.FetchWorld.invocations(
              new Engine(temp.resolve("ae").toAbsolutePath()),
              temp,
              machine.resolve("servers.json"),
              "main",
              "minecraft:overworld",
              "0,0,100,100");
      var copied = new ArrayList<String>();
      for (int index = 0; index < expected.size(); index++) {
        var part = index == 0 ? "fetchWorld" : "fetchWorldCommand2";
        var preview = (JTextArea) find(p, part + "Preview");
        var block = (CommandBlock) SwingUtilities.getAncestorOfClass(CommandBlock.class, preview);
        assertEquals(
            "Studio will read 100 by 100 chunks of minecraft:overworld from main, starting at"
                + " chunk 0, 0, then the server’s block list. Both are saved in this site. The"
                + " world is not changed.",
            ((JTextArea) find(p, "fetchWorldEffect")).getText());
        assertTrue(!block.foldToggle().isSelected(), "commands start folded");
        block.foldToggle().doClick();
        var command = expected.get(index);
        var exact = CommandConfirmation.commands(List.of(command));
        assertEquals(exact, preview.getText());
        assertTrue(block.details().getText().endsWith(command.preview()));
        assertTrue(
            preview
                .getAccessibleContext()
                .getAccessibleName()
                .startsWith("Command " + (index + 1) + " of 2"));
        assertTrue(find(p, part + "FullCommand").isVisible());
        block.copier(copied::add);
        block.copyButton().doClick();
      }
      assertEquals(CommandConfirmation.commands(expected), String.join("\n\n", copied));
      assertEquals("Cancel", p.closeButton().getText());
      assertNull(p.defaultButton());
      assertTrue(Buttons.acts((JButton) find(p, "fetchWorldRun")));
      assertEquals(0, batches.size());
    });
    SwingUtilities.invokeAndWait(() -> panel.get().close());
  }

  @Test
  void savedRegionsArePickedAndNothingRunsBeforeTheButton() throws Exception {
    var batches = new ArrayList<List<Invocation>>();
    var panel = new AtomicReference<FetchWorldPanel>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new FetchWorldPanel(
              temp,
              null,
              () -> {},
              frozen -> {
                batches.add(frozen);
                return succeeding(frozen);
              }));
      var p = panel.get();
      LocalCommandPanel.withEngine(
          p, WorkspaceEngine.fixed(new Engine(temp.resolve("ae").toAbsolutePath())));
      LocalCommandPanel.withDefaults(p, defaults(null));
      @SuppressWarnings("unchecked")
      var region = (JComboBox<String>) find(p, "fetchWorldRegion");
      assertEquals("north", region.getSelectedItem());
      assertEquals("-10", text(p, "fetchWorldCz"));
      ((JTextField) find(p, "fetchWorldCz")).setText("-12");
      assertEquals("Custom", region.getSelectedItem());
      assertTrue(((JTextArea) find(p, "fetchWorldPreview")).getText().contains("0,-12,10,10"));
      region.setSelectedItem("north");
      assertEquals("-10", text(p, "fetchWorldCz"));
      assertEquals(0, batches.size());
    });
    SwingUtilities.invokeAndWait(() -> panel.get().close());
  }

  @Test
  void runningFetchesBothUnderOneBatchAndRemembersTheChoice() throws Exception {
    var root = temp.resolve("config/sites");
    var memory = SiteMemory.open(SiteMemory.prepare(root, temp), 10, (failure, retry) -> {});
    var batches = new ArrayList<List<Invocation>>();
    var panel = new AtomicReference<FetchWorldPanel>();
    var owner = new LocalCommandRuns();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new FetchWorldPanel(
              temp,
              null,
              () -> {},
              frozen -> {
                batches.add(frozen);
                return succeeding(frozen);
              }));
      var p = LocalCommandPanel.withOwner(panel.get(), owner);
      CommandTestHooks.remember(p, memory);
      LocalCommandPanel.withEngine(
          p, WorkspaceEngine.fixed(new Engine(temp.resolve("ae").toAbsolutePath())));
      LocalCommandPanel.withDefaults(
          p, defaults(new SiteState.Region("minecraft:overworld", 1, 2, 3, 4)));
      ((JButton) find(p, "fetchWorldRun")).doClick();
    });
    try {
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (owner.history(temp, "fetchWorld").isEmpty()
          || owner.history(temp, "fetchWorld").get(0).running()) {
        assertTrue(System.nanoTime() < deadline, "fetch did not finish");
        Thread.sleep(10);
      }
      assertEquals(1, batches.size());
      assertEquals(2, batches.get(0).size());
      // The panel remembers the choice in an event posted once the run has ended.
      SwingTestSignals.awaitState(
          () -> memory.state().server() != null, "the panel to remember the server");
      SwingUtilities.invokeAndWait(() -> {
        var state = memory.state();
        assertEquals("main", state.server());
        assertEquals(new SiteState.Region("minecraft:overworld", 1, 2, 3, 4), state.region());
        assertEquals("Close", panel.get().closeButton().getText());
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        panel.get().close();
        memory.close();
      });
    }
  }

  @Test
  void aBlankServersFileOrBadRegionDisablesRun() throws Exception {
    var panel = new AtomicReference<FetchWorldPanel>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(new FetchWorldPanel(temp, null, () -> {}, FetchWorldPanelTest::succeeding));
      var p = panel.get();
      LocalCommandPanel.withEngine(
          p, WorkspaceEngine.fixed(new Engine(temp.resolve("ae").toAbsolutePath())));
      LocalCommandPanel.withDefaults(
          p, defaults(new SiteState.Region("minecraft:overworld", 0, 0, 1, 1)));
      assertTrue(Buttons.acts((JButton) find(p, "fetchWorldRun")));
      ((JTextField) find(p, "fetchWorldCountX")).setText("x");
      BlockedButtons.assertInert((JButton) find(p, "fetchWorldRun"));
      ((JTextField) find(p, "fetchWorldCountX")).setText("0");
      BlockedButtons.assertInert((JButton) find(p, "fetchWorldRun"));
      ((JTextField) find(p, "fetchWorldCountX")).setText("1");
      assertTrue(Buttons.acts((JButton) find(p, "fetchWorldRun")));
      ((JTextField) find(p, "fetchWorldConfiguration")).setText("");
      BlockedButtons.assertInert((JButton) find(p, "fetchWorldRun"));
    });
    SwingUtilities.invokeAndWait(() -> panel.get().close());
  }

  @Test
  void screenshotsInEveryTheme() throws Exception {
    Path output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    for (Theme theme : Theme.values()) {
      var panel = new AtomicReference<FetchWorldPanel>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        panel.set(new FetchWorldPanel(temp, null, () -> {}, FetchWorldPanelTest::succeeding));
        var p = panel.get();
        LocalCommandPanel.withEngine(
            p, WorkspaceEngine.fixed(new Engine(temp.resolve("ae").toAbsolutePath())));
        LocalCommandPanel.withDefaults(
            p, defaults(new SiteState.Region("minecraft:overworld", 0, 0, 100, 100)));
      });
      SwingUtilities.invokeAndWait(() -> {
        var p = panel.get();
        StudioTheme.refreshTree(p);
        var size = p.getPreferredSize();
        assertEquals(DialogScaffold.Width.COMPACT.pixels(), size.width);
        p.setSize(size);
        layout(p);
        assertTrue(find(p, "fetchWorldRun").getWidth() > 0);
        assertTrue(
            find(p, "fetchWorldRun").getY() + find(p, "fetchWorldRun").getHeight() <= size.height);
        var image = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        p.printAll(graphics);
        graphics.dispose();
        try {
          ImageIO.write(
              image, "png", output.resolve("fetch-world-" + theme.id() + ".png").toFile());
        } catch (java.io.IOException failure) {
          throw new AssertionError(failure);
        }
      });
      SwingUtilities.invokeAndWait(() -> panel.get().close());
    }
  }

  private static String text(Container root, String name) {
    return ((JTextField) find(root, name)).getText();
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (Component child : container.getComponents()) layout(child);
  }

  private static Component find(Container root, String name) {
    for (Component child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container nested) {
        Component found = find(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
