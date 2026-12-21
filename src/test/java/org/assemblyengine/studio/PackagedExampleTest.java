package org.assemblyengine.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.zip.ZipFile;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JRootPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.actions.KeyBindings;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.cli.EngineLocator;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lifecycle.ChildProcesses;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.LanguageServer.Run;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.QuickPicker;
import org.assemblyengine.studio.view3d.SamplePreviewCapture;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.workspace.SampleBlockBrowse;
import org.assemblyengine.studio.workspace.StudioDesk;
import org.assemblyengine.studio.workspace.WorkspaceFrame;
import org.assemblyengine.studio.workspace.WorkspaceView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PackagedExampleTest {
  private static final String EXAMPLE = "file.open-example";
  private static final String BROWSE = "studio.choose-block";
  private static final String RIDGE_BLOCK = "minecraft:prismarine_bricks";
  private static final String GRASS_BLOCK = "minecraft:grass_block";
  private static final Path DESIGN = Path.of("pavilion.ae");
  private static final Path BLOCK_LISTS = Path.of("starter/block-lists/pavilion");
  private static final Path RECORDING = Path.of("starter/serve/scene.jsonl");

  @TempDir Path temporary;

  @Test
  void standaloneWelcomeOpensTheExampleAndKeepsPackagedFilesIntact() throws Exception {
    var installed = unpack();
    var before = files(installed.resolve("demo"));
    assertEquals(
        Set.copyOf(ExampleSite.inventory().stream().map(Path::of).toList()), before.keySet());
    runFromElsewhere(installed, "available");
    checkBlockStates(installed.resolve("demo").resolve(BLOCK_LISTS));
    assertEquals(before, files(installed.resolve("demo")));
    Files.delete(installed.resolve("demo").resolve(RECORDING));
    runFromElsewhere(installed, "missing");
    before.remove(RECORDING);
    assertEquals(before, files(installed.resolve("demo")));
  }

  private static void checkBlockStates(Path directory) throws IOException {
    try (var files = Files.list(directory)) {
      var lists = files.toList();
      assertEquals(1, lists.size());
      var blocks = Json.object(Json.object(Json.read(lists.getFirst())).get("blocks"));
      var grass = Json.object(blocks.get(GRASS_BLOCK));
      assertEquals(
          Map.of(
              "default",
              Map.of("snowy", "false"),
              "properties",
              Map.of("snowy", List.of("false", "true"))),
          grass.get("states"));
      assertEquals(
          Map.of("block_entity", false), Json.object(blocks.get("minecraft:air")).get("traits"));
    }
  }

  private Path unpack() throws IOException {
    var root = Files.createDirectory(temporary.resolve("distribution"));
    try (var archive = new ZipFile(System.getProperty("studio.test.distribution"))) {
      for (var entry : archive.stream().filter(entry -> !entry.isDirectory()).toList()) {
        var path = root.resolve(entry.getName()).normalize();
        assertTrue(path.startsWith(root));
        Files.createDirectories(path.getParent());
        try (var bytes = archive.getInputStream(entry)) {
          Files.copy(bytes, path);
        }
      }
    }
    return root.resolve("assembly-studio");
  }

  private void runFromElsewhere(Path installed, String state) throws Exception {
    var launch = Files.createDirectory(temporary.resolve(state));
    var cwd = Files.createDirectory(launch.resolve("working directory"));
    var home = Files.createDirectory(launch.resolve("home"));
    var scratch = Files.createDirectory(launch.resolve("scratch"));
    var log = launch.resolve("studio.log");
    var testClasses =
        Path.of(Probe.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    var builder =
        new ProcessBuilder(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-Djava.awt.headless=true",
            "-Duser.home=" + home,
            "-Djava.io.tmpdir=" + scratch,
            "--add-exports=java.desktop/com.apple.eawt.event=ALL-UNNAMED",
            "--add-exports=java.desktop/com.apple.eawt=ALL-UNNAMED",
            "--enable-native-access=ALL-UNNAMED",
            "-cp",
            installed.resolve("lib/*") + File.pathSeparator + testClasses,
            Probe.class.getName(),
            installed.toString(),
            state);
    builder.environment().put("PATH", cwd.toString());
    var process =
        builder
            .directory(cwd.toFile())
            .redirectErrorStream(true)
            .redirectOutput(log.toFile())
            .start();
    if (!process.waitFor(40, TimeUnit.SECONDS)) {
      process.destroyForcibly().waitFor();
      throw new AssertionError("Studio didn’t exit.\n" + Files.readString(log));
    }
    assertEquals(0, process.exitValue(), Files.readString(log));
    try (var files = Files.list(scratch)) {
      assertTrue(
          files.noneMatch(
              file -> file.getFileName().toString().startsWith("assembly-studio-example-")),
          "Studio removes its working copy after exit");
    }
  }

  private record FileIdentity(FileTime modified, String sha256) {}

  private static Map<Path, FileIdentity> files(Path directory) throws Exception {
    var sha256 = MessageDigest.getInstance("SHA-256");
    var fingerprints = new HashMap<Path, FileIdentity>();
    try (var files = Files.walk(directory)) {
      for (var file : files.filter(Files::isRegularFile).toList()) {
        var digest = HexFormat.of().formatHex(sha256.digest(Files.readAllBytes(file)));
        fingerprints.put(
            directory.relativize(file), new FileIdentity(Files.getLastModifiedTime(file), digest));
      }
    }
    return fingerprints;
  }

  /// Runs with only the shipped application and dependencies on the application classpath.
  public static final class Probe {
    private Probe() {}

    private record Capture(Path directory, Dimension size, Theme theme) {}

    public static void main(String[] args) throws Exception {
      var screenshots =
          args.length > 2
              ? new Capture(
                  Path.of(args[2]),
                  new Dimension(Integer.parseInt(args[4]), Integer.parseInt(args[5])),
                  Theme.byId(args[3]))
              : null;
      verify(Path.of(args[0]), args[1].equals("missing"), screenshots);
      require(Window.getWindows().length == 0, "Exploring must not show a native prompt");
    }

    private static void verify(Path installed, boolean missing, Capture screenshots)
        throws Exception {
      var root = StudioMain.applicationRoot();
      require(Files.isSameFile(installed, root), "Studio found the wrong installation");
      var preferences =
          StudioPreferences.deferred(
              Path.of(
                  System.getProperty("user.home"),
                  ".config",
                  "assembly-studio",
                  "preferences.properties"));
      require(
          EngineLocator.locate(
                  preferences.enginePath().orElse(null), preferences.runtimesDirectory())
              .isEmpty(),
          "The packaged example must be opened without an available Engine");
      var screens = new Screens(root, preferences);
      var chosen = new ArrayList<Screens.SiteSelection>();
      var theme = screenshots == null ? Theme.DARK : screenshots.theme();
      Screens.launchSavedSites(
              preferences,
              () -> registerExample(screens, chosen, theme),
              site -> {
                throw new AssertionError("First launch unexpectedly restored a site");
              })
          .get(10, TimeUnit.SECONDS);
      require(
          chosen.size() == 3 && chosen.stream().distinct().count() == 1,
          "The button, menu and shortcut should choose the same example");
      var selection = chosen.getFirst();
      checkNamedSitePreferences(screens, selection.path(), preferences);
      var windowPreferences = screens.workspacePreferences(selection);
      if (missing) {
        checkMissingExample(screens, selection);
      } else {
        var site = screens.readSite(selection);
        require(site.isDemo(), "The example must use the recorded language server");
        require(!site.root().startsWith(root), "The example must have a separate working copy");
        require(site.lsp().diagnostics().isEmpty(), "The Engine reports no source findings");
        require(
            site.plans().isEmpty() && site.receipts().isEmpty(), "No plan or receipt is stored");
        var savedText = inspectAndSave(site, windowPreferences, screenshots);
        checkReopenedExample(
            screens.readSite(selection), site.root(), savedText, windowPreferences);
      }
      require(
          preferences.recentSites().isEmpty() && preferences.startupSites().isEmpty(),
          "The example must leave site history empty");
      WorkspaceFrame.closeWrites(preferences.flushWrites()).completion().get(5, TimeUnit.SECONDS);
      require(Files.notExists(preferences.directory()), "Exploring must not write user settings");
      require(ChildProcesses.shared().running().isEmpty(), "The example must not start an Engine");
    }

    private static void registerExample(
        Screens screens, List<Screens.SiteSelection> chosen, Theme theme) {
      StudioTheme.install(theme);
      StudioDesk.install();
      var context = screens.new WelcomeActions(null, chosen::add, ignored -> Optional.empty());
      var panel = context.createPanel();
      require(panel.selectedRecent() == null, "First launch must start with empty recent sites");
      var button =
          (JButton)
              find(
                  panel,
                  component ->
                      component instanceof JButton item
                          && EXAMPLE.equals(item.getClientProperty("studio.actionId")));
      require(
          button != null && button.isEnabled(), "Welcome must offer the example without an engine");
      require(
          "Open sample".equals(button.getAccessibleContext().getAccessibleName()),
          "The example button needs an accessible name");
      button.doClick();
      var file = MenuBars.build(context).getMenu(0);
      var item =
          Arrays.stream(file.getMenuComponents())
              .filter(part ->
                  part instanceof JMenuItem menu
                      && EXAMPLE.equals(menu.getClientProperty("studio.actionId")))
              .map(JMenuItem.class::cast)
              .findFirst()
              .orElseThrow();
      item.doClick();
      var key = item.getAccelerator();
      require(key != null, "The File menu needs a key equivalent");
      var window = new JRootPane();
      window.setContentPane(panel);
      KeyBindings.install(window, JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, context);
      require(
          SwingUtilities.processKeyBindings(
              new KeyEvent(
                  button,
                  KeyEvent.KEY_PRESSED,
                  0,
                  key.getModifiers(),
                  key.getKeyCode(),
                  KeyEvent.CHAR_UNDEFINED)),
          "Welcome must route the example shortcut");
    }

    private static void checkNamedSitePreferences(
        Screens screens, Path folder, StudioPreferences preferences) {
      for (boolean recorded : List.of(false, true)) {
        var selection = new Screens.SiteSelection(folder, recorded, null);
        require(
            screens.workspacePreferences(selection) == preferences,
            "Named sites must keep their own preferences");
      }
    }

    private static void checkMissingExample(Screens screens, Screens.SiteSelection selected) {
      try {
        screens.readSite(selected);
      } catch (IOException missing) {
        require(
            missing.getMessage().contains(RECORDING.toString()),
            "The missing recording must be identified");
        return;
      }
      throw new AssertionError("An incomplete example opened");
    }

    private static String inspectAndSave(
        DemoSite site, StudioPreferences preferences, Capture screenshots) throws Exception {
      var file = site.root().resolve(DESIGN);
      var source = Files.readString(file);
      var edit = "\n// Example edit\n";
      var workspace = openWorkspace(site, preferences);
      try {
        await(() -> onEdt(() -> !workspace.loading()));
        var view = onEdt(() -> (View3dPane) find(workspace, View3dPane.class::isInstance));
        require(view != null, "The preview must be present");
        await(() -> onEdt(() -> view.previewProgressUnavailable("scene.cancel-loading") != null));
        await(() ->
            onEdt(() ->
                find(
                        workspace,
                        component ->
                            component instanceof JTextComponent text
                                && "minecraft:polished_andesite".equals(text.getText()))
                    != null));
        require(
            onEdt(() -> view.previewProgressUnavailable("scene.retry-loading") != null),
            "The published workspace must load its own scene");
        require(
            onEdt(() -> view.designState().facts().cells() == DesignState.Cells.HERE),
            "The 3D scene must draw the recorded design as well as the terrain");
        var frame = site.recording().orElseThrow().frame().orElseThrow().extent();
        if (screenshots != null) {
          SamplePreviewCapture.write(
              workspace, view, screenshots.directory(), screenshots.size(), screenshots.theme());
          onEdt(() -> {
            workspace.run("scene.mode-3d");
            return null;
          });
        }
        SamplePreviewCapture.checkFraming(workspace, view, frame);
        checkTop(workspace, view);
        onEdt(() -> {
          var hint = find(view, component -> "previewGripHint".equals(component.getName()));
          require(
              hint != null && !hint.isVisible(),
              "The read-only platform must not advertise grip edits");
          require(
              view.selectedGripUnavailable() != null, "The platform must not offer editable grips");
          return null;
        });
        inspectSource(workspace, source);
        SamplePreviewCapture.pickRidge(workspace, view);
        browseRidge(workspace, source, sampleBlocks(site), screenshots);
        require(
            Files.readString(file).equals(source), "Browsing must leave the design file intact");
        SamplePreviewCapture.pickInlayInSide(workspace, view);
        saveSource(workspace, source, edit);
        await(() -> Files.readString(file).equals(source + edit));
        await(() -> onEdt(() -> !workspace.loading()));
        // Saving moves the caret, so select the inlay again to prove the next click selects ridge.
        SamplePreviewCapture.pickInlayInSide(workspace, view);
        SamplePreviewCapture.pickRidge(workspace, view);
        await(() -> onEdt(() -> "ridge".equals(view.sliceView().selected())));
        checkPlans(workspace);
        closeWorkspace(workspace);
        return source + edit;
      } finally {
        dispose(workspace);
      }
    }

    private static void checkTop(WorkspaceView workspace, View3dPane view) throws Exception {
      onEdt(() -> {
        workspace.run("scene.mode-plan");
        SamplePreviewCapture.layout(workspace);
        var top = view.sliceView();
        require(top.layerY() == 0, "Top should start on the platform's layer");
        top.fit();
        return null;
      });
      // The origin chunk is the terrain under the slice, even outside the design's footprint.
      await(() ->
          onEdt(() -> {
            var top = view.sliceView();
            var pixel = top.placementPixel(2, 0, 8);
            var ground = top.levelCell((int) pixel[0], (int) pixel[1], null);
            return new Point(2, -1, 8).equals(ground);
          }));
    }

    private static void inspectSource(WorkspaceView workspace, String source) throws Exception {
      onEdt(() -> {
        workspace.run("view.inspector");
        var name =
            (JLabel)
                find(workspace, component -> "inspectorElementName".equals(component.getName()));
        require(
            name != null && "platform".equals(name.getText()), "The first declaration is selected");
        require(workspace.commandLine("server.fetch-world") == null, "No sample fetch command");
        require(workspace.unavailableReason("server.servers") != null, "No server access");
        require(
            workspace.unavailableReason("engine.change-block-list") != null,
            "The sample list must not become a selectable Engine input");
        require(
            workspace.unavailableReason("studio.build-textures") != null,
            "Building textures requires a local site");
        require(workspace.unavailableReason("demo.paused") != null, "No unrecorded demo states");
        var editor = sourceEditor(workspace, source);
        require(editor != null, "The recorded design file must open in the editor");
        require(editor.getCaretPosition() == 0, "Source opens at the first declaration");
        return null;
      });
    }

    private static void checkPlans(WorkspaceView workspace) throws Exception {
      onEdt(() -> {
        workspace.run("view.plan");
        return null;
      });
      await(() ->
          onEdt(() -> {
            var status =
                (JTextComponent)
                    find(
                        workspace,
                        component -> "currentDesignPlanStatus".equals(component.getName()));
            return status != null
                && status.getText().equals("This sample contains no saved plans or receipts.");
          }));
    }

    private static void saveSource(WorkspaceView workspace, String source, String edit)
        throws Exception {
      onEdt(() -> {
        var editor = sourceEditor(workspace, source);
        require(editor != null, "The design must still be open after browsing");
        editor.setCaretPosition(source.length());
        editor.replaceSelection(edit);
        workspace.run("file.save");
        return null;
      });
    }

    private static List<String> sampleBlocks(DemoSite site) {
      var terrain = Stream.of("minecraft:air", "minecraft:dirt", GRASS_BLOCK, "minecraft:stone");
      var language = site.lsp();
      var design =
          language.elements().stream()
              .map(element -> language.elementCells(element.name()).orElseThrow())
              .flatMap(cells -> cells.runs().stream())
              .map(Run::block);
      return Stream.concat(terrain, design).distinct().sorted().toList();
    }

    private static void browseRidge(
        WorkspaceView workspace, String source, List<String> expected, Capture screenshots)
        throws Exception {
      await(() ->
          onEdt(() -> {
            var name =
                (JLabel)
                    find(
                        workspace, component -> "inspectorElementName".equals(component.getName()));
            var block = blockField(workspace);
            return name != null
                && "ridge".equals(name.getText())
                && block != null
                && RIDGE_BLOCK.equals(block.getText())
                && workspace.unavailableReason(BROWSE) == null;
          }));
      var opened =
          onEdt(() -> {
            var button =
                (JButton)
                    find(
                        workspace,
                        component ->
                            component instanceof JButton item
                                && BROWSE.equals(item.getClientProperty("studio.actionId")));
            require(button != null && button.isEnabled(), "The ridge must offer Browse blocks");
            require(
                button.getText().equals("Browse blocks…"), "The demo offers a read-only browser");
            var popup = SampleBlockBrowse.observe(workspace);
            require(
                button.getAccessibleContext().getAccessibleAction().doAccessibleAction(0),
                "The demo browser opens through its accessible action");
            return popup;
          });
      await(() ->
          onEdt(() -> {
            // A failed or pending block list read keeps its own line under the Block field.
            var notice =
                (JTextComponent)
                    find(workspace, component -> "blockListMessage".equals(component.getName()));
            if (notice != null)
              require(!notice.getText().contains("couldn’t read"), notice.getText());
            // Once the list is read, the pane states once above the settings that the form is
            // read-only, and the block field carries the same reason for its tooltip and for a
            // screen reader rather than repeating it under the field.
            var field = blockField(workspace);
            var reason = field.getAccessibleContext().getAccessibleDescription();
            return opened.isDone()
                && notice == null
                && reason != null
                && reason.contains("read-only")
                && field.getToolTipText().contains("read-only")
                && readOnlyNoteShows(workspace);
          }));
      onEdt(() -> {
        var picker = opened.join();
        if (screenshots != null) {
          SampleBlockBrowse.capture(
              picker,
              screenshots
                  .directory()
                  .resolve("pavilion-blocks-" + screenshots.theme().id() + ".png"));
        }
        checkBlockResults(picker, expected);
        var block = blockField(workspace);
        require(
            RIDGE_BLOCK.equals(block.getText()) && !block.isEditable(),
            "Browsing leaves the ridge block unchanged");
        require(
            sourceEditor(workspace, source) != null, "Browsing must leave the editor text intact");
        return null;
      });
    }

    /// The read-only reason the Inspector shows in place, as text, rather than only in a tooltip.
    private static boolean readOnlyNoteShows(WorkspaceView workspace) {
      return find(
              workspace,
              component ->
                  component instanceof JTextComponent text
                      && !(component instanceof JTextField)
                      && visibleWithin(component, workspace)
                      && text.getText().toLowerCase(Locale.ROOT).contains("read-only"))
          != null;
    }

    private static boolean visibleWithin(Component component, Component root) {
      for (var at = component; at != null && at != root; at = at.getParent())
        if (!at.isVisible()) return false;
      return true;
    }

    private static JTextField blockField(WorkspaceView workspace) {
      return (JTextField) find(workspace, component -> "field-block".equals(component.getName()));
    }

    private static void checkBlockResults(QuickPicker<String> picker, List<String> expected) {
      require(
          picker.rows().equals(expected),
          "The block browser should show all sample blocks, found " + picker.rows());
      require(
          RIDGE_BLOCK.equals(picker.results().getSelectedValue()),
          "The ridge block is selected first");
      checkPrismarineNames(picker);
      picker.search().setText("minecraft:dark_prismarine");
      require(picker.rows().equals(List.of("minecraft:dark_prismarine")), "Filter by block ID");
      picker.search().setText("polished granite");
      require(
          picker.rows().equals(List.of("minecraft:polished_granite")), "Filter by display name");
      var search = picker.search();
      var enter = search.getInputMap().get(KeyStroke.getKeyStroke("ENTER"));
      search
          .getActionMap()
          .get(enter)
          .actionPerformed(new ActionEvent(search, ActionEvent.ACTION_PERFORMED, "choose"));
    }

    private static void checkPrismarineNames(QuickPicker<String> picker) {
      var darkPrismarine = "minecraft:dark_prismarine";
      var refusal = "This demo block setting is read-only.";
      picker.search().setText("prisma");
      require(picker.rows().equals(List.of(RIDGE_BLOCK, darkPrismarine)), "Search for prismarine");
      var list = picker.results().getAccessibleContext();
      var selection = list.getAccessibleSelection();
      var selected = selection.getAccessibleSelection(0).getAccessibleContext();
      require(
          ("Prismarine bricks, " + RIDGE_BLOCK + ", " + refusal)
              .equals(selected.getAccessibleName()),
          "Selected row was named " + selected.getAccessibleName());
      var other = list.getAccessibleChild(1).getAccessibleContext();
      require(
          ("Dark prismarine, " + darkPrismarine + ", " + refusal).equals(other.getAccessibleName()),
          "Other row was named " + other.getAccessibleName());
      require(
          (darkPrismarine + ". " + refusal).equals(other.getAccessibleDescription()),
          "The description keeps the ID and the read-only explanation");
    }

    private static void checkReopenedExample(
        DemoSite reopened, Path firstRoot, String savedText, StudioPreferences preferences)
        throws Exception {
      require(reopened.root().equals(firstRoot), "Welcome should reopen the same working copy");
      var workspace = openWorkspace(reopened, preferences);
      try {
        await(() -> onEdt(() -> !workspace.loading()));
        require(
            onEdt(() -> sourceEditor(workspace, savedText) != null),
            "The reopened workspace must show the saved text");
        closeWorkspace(workspace);
      } finally {
        dispose(workspace);
      }
    }

    private static WorkspaceView openWorkspace(DemoSite site, StudioPreferences preferences)
        throws Exception {
      return onEdt(() -> WorkspaceView.of(site).onQuit(() -> {}).preferences(preferences).build());
    }

    private static void closeWorkspace(WorkspaceView workspace) throws Exception {
      var closed = new CompletableFuture<Void>();
      onEdt(() -> {
        workspace.requestClose(
            () -> closed.complete(null),
            () ->
                closed.completeExceptionally(
                    new AssertionError("Closing the saved sample was blocked")));
        return null;
      });
      closed.get(5, TimeUnit.SECONDS);
    }

    private static void dispose(WorkspaceView workspace) throws Exception {
      onEdt(() -> {
        workspace.dispose();
        return null;
      });
    }

    private static JTextComponent sourceEditor(WorkspaceView workspace, String source) {
      return (JTextComponent)
          find(
              workspace,
              component ->
                  component instanceof JTextComponent text && text.getText().equals(source));
    }

    private static Component find(Component root, Predicate<Component> matches) {
      if (matches.test(root)) return root;
      if (root instanceof Container parent) {
        for (var child : parent.getComponents()) {
          var found = find(child, matches);
          if (found != null) return found;
        }
      }
      return null;
    }

    private static <T> T onEdt(Callable<T> operation) throws Exception {
      var result = new FutureTask<>(operation);
      SwingUtilities.invokeAndWait(result);
      return result.get();
    }

    private static void await(Callable<Boolean> complete) throws Exception {
      var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
      while (!complete.call()) {
        require(System.nanoTime() < deadline, "The workspace did not finish the operation");
        Thread.sleep(20);
      }
    }

    private static void require(boolean condition, String message) {
      if (!condition) throw new AssertionError(message);
    }
  }
}
