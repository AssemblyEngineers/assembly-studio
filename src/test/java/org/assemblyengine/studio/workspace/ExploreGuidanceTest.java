package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.CellEditorWorkspaceTest.onEdt;
import static org.assemblyengine.studio.workspace.StudioDeskTest.find;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.FixtureSite;
import org.assemblyengine.studio.actions.Availability;
import org.assemblyengine.studio.actions.SiteActions.SiteAction;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.workspace.drawing.DrawingTestHooks;
import org.assemblyengine.studio.workspace.drawing.ToolBlocker;
import org.assemblyengine.studio.workspace.engine.EngineTestHooks;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// What Explore says about a tool, and why it will not start: the description stays put, the
/// readiness reason sits beside it, and a click always answers. Runs against the independent test
/// extension and the Earthworks fixture so that Studio stays generic.
class ExploreGuidanceTest {
  private static final Path TEST_EXTENSION = Path.of("fixtures/test-extension/site");
  private static final String GREET = "extension.fixture.test.action.greet";
  private static final String BLOCKED = "extension.fixture.action.blocked";

  @TempDir Path directory;
  private final StandIns standIns = new StandIns();

  @Test
  void aSearchWithNoMatchesSaysSoWithoutBlamingAnExtension() throws Exception {
    var owner = openTestExtension(Theme.DARK, "allowed");
    try {
      owner.extensionSession().ready().get(10, TimeUnit.SECONDS);
      await(() -> find(explore(owner), JButton.class, GREET) != null);
      onEdt(() -> {
        var search = find(explore(owner), JTextField.class, null);
        search.setText("zzzz");
        var explore = explore(owner);
        assertEquals("No tools match “zzzz”.", label(explore, "exploreNoMatches").getText());
        assertNull(find(explore, JLabel.class, "exploreExtensionStatus"));
        assertNull(find(explore, JTextArea.class, "exploreExtensionHelp"));
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(owner::dispose);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aPermissionRefusalReadsDifferentlyFromAnEmptySearch(Theme theme) throws Exception {
    var owner = openTestExtension(theme, "declined");
    try {
      owner.extensionSession().ready().get(10, TimeUnit.SECONDS);
      await(() -> find(explore(owner), JButton.class, "extensions.manage") != null);
      onEdt(() -> {
        var explore = explore(owner);
        assertNull(find(explore, JLabel.class, "exploreNoMatches"), "browsing finds tools");
        assertEquals(
            "Extensions that didn’t load", label(explore, "exploreExtensionStatus").getText());
        var search = find(explore, JTextField.class, null);
        search.setText("zzzz");
        assertEquals("No tools match “zzzz”.", label(explore, "exploreNoMatches").getText());
        assertEquals(
            "Extensions that didn’t load", label(explore, "exploreExtensionStatus").getText());
        capture(owner, "permission", theme);
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(owner::dispose);
    }
  }

  @Test
  void aContributedToolNamesItsContributorAndKeepsItsDescription() throws Exception {
    var owner = openTestExtension(Theme.DARK, "allowed");
    try {
      owner.extensionSession().ready().get(10, TimeUnit.SECONDS);
      await(() -> find(explore(owner), JButton.class, GREET) != null);
      onEdt(() -> {
        var explore = explore(owner);
        assertNotNull(find(explore, JButton.class, GREET));
        assertEquals("From Fixture test", label(explore, "exploreContributor").getText());
        assertEquals("Show a greeting in the inspector.", text(explore, GREET + ".description"));
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(owner::dispose);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aToolThatBecomesUnavailableKeepsItsDescriptionAndGainsAReason(Theme theme) throws Exception {
    var owner = openDemo(theme);
    var reason = new AtomicReference<String>();
    try {
      onEdt(() -> {
        owner
            .siteActions()
            .register(SiteAction.of(BLOCKED, "Fixture pad", () -> {}).availableWhen(reason::get));
        return null;
      });
      onEdt(() -> {
        var explore = explore(owner);
        assertTrue(Buttons.acts(find(explore, JButton.class, BLOCKED)));
        reason.set("Wait for the survey to load.");
        owner.siteActions().remove(BLOCKED);
        owner
            .siteActions()
            .register(SiteAction.of(BLOCKED, "Fixture pad", () -> {}).availableWhen(reason::get));
        return null;
      });
      onEdt(() -> {
        var explore = explore(owner);
        showUnavailable(explore);
        var row = find(explore, JButton.class, BLOCKED);
        assertFalse(Buttons.acts(row));
        assertEquals("Wait for the survey to load.", text(explore, BLOCKED + ".reason"));
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(owner::dispose);
    }
  }

  @Test
  void aCommandWithNoUseInThisSiteHasNoRow() throws Exception {
    var owner = openDemo(Theme.DARK);
    try {
      onEdt(() -> {
        var explore = explore(owner);
        // A recorded site takes no new files, so its registry leaves the command out.
        assertInstanceOf(Availability.Hidden.class, Availability.of(owner, "file.new-design"));
        assertNull(find(explore, JButton.class, "file.new-design"));
        assertNull(find(explore, JLabel.class, "file.new-design.description"));
        assertNotNull(find(explore, JButton.class, "go.element"));
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(owner::dispose);
    }
  }

  @Test
  void pressingABlockedToolExplainsItAndNamesTheStepThatUnblocksIt() throws Exception {
    var owner = openUntrusted();
    var asked = new ArrayList<String>();
    try {
      onEdt(() -> {
        standIns.newDesignFile.set((suggested, blocked, io, created) -> asked.add(suggested));
        owner
            .siteActions()
            .register(
                SiteAction.of(BLOCKED, "Fixture pad", () -> {})
                    .availableWhen(() -> DrawingTestHooks.text(ToolBlocker.NO_DESIGN_FILE)));
        return null;
      });
      onEdt(() -> {
        var explore = explore(owner);
        showUnavailable(explore);
        var row = find(explore, JButton.class, BLOCKED);
        assertFalse(Buttons.acts(row));
        assertEquals(
            "Create a design file to draw in. Press to create a design file.",
            text(explore, BLOCKED + ".reason"));
        press(row);
        assertEquals(1, asked.size(), "the press opens New design file");
        for (int key : new int[] {KeyEvent.VK_ENTER, KeyEvent.VK_SPACE})
          for (var listener : row.getKeyListeners())
            listener.keyPressed(
                new KeyEvent(row, KeyEvent.KEY_PRESSED, 0, 0, key, KeyEvent.CHAR_UNDEFINED));
        assertEquals(3, asked.size(), "Enter and Space lead there too");
        assertTrue(
            texts(owner).contains("Create a design file to draw in. Opening New design file."),
            "the click explains itself in the status line");
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(owner::dispose);
    }
  }

  @Test
  void aBlockedToolThatNeedsASelectionNamesFindingAnElement() throws Exception {
    var owner = openDemo(Theme.DARK);
    try {
      onEdt(() -> {
        owner
            .siteActions()
            .register(
                SiteAction.of(BLOCKED, "Fixture pad", () -> {})
                    .availableWhen(() -> DrawingTestHooks.text(ToolBlocker.SELECT_ELEMENT)));
        return null;
      });
      onEdt(() -> {
        showUnavailable(explore(owner));
        assertEquals(
            "Select an element first. Press to find an element.",
            text(explore(owner), BLOCKED + ".reason"));
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(owner::dispose);
    }
  }

  @Test
  void enterOnABlockedFirstMatchExplainsInsteadOfDoingNothing() throws Exception {
    var owner = openDemo(Theme.DARK);
    try {
      onEdt(() -> {
        owner
            .siteActions()
            .register(
                SiteAction.of(BLOCKED, "Fixture pad", () -> {})
                    .availableWhen(() -> "Wait for the survey to load."));
        return null;
      });
      onEdt(() -> {
        var search = find(explore(owner), JTextField.class, null);
        search.setText("fixture pad");
        search.postActionEvent();
        assertTrue(texts(owner).contains("Wait for the survey to load."));
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(owner::dispose);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  @EnabledIfEnvironmentVariable(named = "STUDIO_NEXT_EARTHWORKS", matches = ".+")
  void relatedToolsSitBesideEachOtherInEarthworksAndTheTestExtension(Theme theme) throws Exception {
    var site = siteFolder();
    FixtureSite.copy(Path.of(System.getenv("STUDIO_NEXT_EARTHWORKS")), site, path -> true);
    addTestComponent(site);
    var owner = openSite(site, theme, "allowed", "allowed");
    try {
      owner.extensionSession().ready().get(15, TimeUnit.SECONDS);
      await(() -> find(explore(owner), JButton.class, GREET) != null);
      onEdt(() -> {
        var explore = explore(owner);
        assertNull(labelNamed(explore, "More extension tools"));
        // The drawing tools wait for a design file, so they sit together in the fold.
        showUnavailable(explore);
        var names = new ArrayList<String>();
        collect(explore, JButton.class, names);
        int landform = names.indexOf("Landform");
        int line = names.indexOf("Landform line");
        assertTrue(
            landform >= 0 && line == landform + 1, "Landform line follows Landform: " + names);
        int water = names.indexOf("Water body");
        assertEquals(water + 1, names.indexOf("Water body channel"), names.toString());
        capture(owner, "earthworks", theme);
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(owner::dispose);
    }
  }

  // Helpers

  /// Where a test puts its site. Trust answers are kept under the folder's real path, which is how
  /// Studio opens it, and an answer that does not match leaves the question open on a real display.
  private Path siteFolder() throws IOException {
    return directory.toRealPath().resolve("site");
  }

  private WorkspaceView openTestExtension(Theme theme, String decision) throws Exception {
    var site = siteFolder();
    copy(TEST_EXTENSION, site);
    return openSite(site, theme, null, decision);
  }

  private WorkspaceView openSite(Path site, Theme theme, String earthworks, String fixture)
      throws Exception {
    var state = directory.resolve("state");
    if (earthworks != null) remember(site, state, "earthworks", earthworks);
    remember(site, state, "fixture.test", fixture);
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    preferences.setSiteTrust(site, true);
    var create =
        new FutureTask<>(() -> {
          StudioTheme.install(theme);
          var previous = WorkspaceView.hostFactory;
          StudioDesk.install();
          try {
            var runs = new MutationRuns();
            var view =
                WorkspaceView.of(DemoSite.openLocal(site))
                    .onQuit(() -> {})
                    .preferences(preferences)
                    .mutationRuns(runs)
                    .startups((path, session, stored, engines, parent, report) ->
                        EngineTestHooks.startup(
                            path,
                            session,
                            stored,
                            engines,
                            (p, answer) -> answer.accept(true),
                            Runnable::run,
                            SwingUtilities::invokeLater,
                            report))
                    .engine(WorkspaceEngine.none())
                    .build();
            proposals(view.proposals()).holdWorkerForTest(CompletableFuture.completedFuture(null));
            view.run("studio.explore");
            return view;
          } finally {
            WorkspaceView.hostFactory = previous;
          }
        });
    SwingUtilities.invokeAndWait(create);
    return create.get();
  }

  /// A local site that can take a new design file. Untrusted, it starts no engine or extension.
  private WorkspaceView openUntrusted() throws Exception {
    var site = siteFolder();
    copy(TEST_EXTENSION, site);
    var preferences =
        new StudioPreferences(directory.resolve("state").resolve("preferences.properties"));
    preferences.setSiteTrust(site, false);
    var owner =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          var previous = WorkspaceView.hostFactory;
          StudioDesk.install();
          try {
            var mutations = new MutationRuns();
            var view =
                WorkspaceView.of(DemoSite.openLocal(site))
                    .changeTheme(theme -> {})
                    .preferences(preferences)
                    .mutationRuns(mutations)
                    .prompts(standIns.prompts())
                    .deliveries(standIns.deliveries())
                    .build();
            view.run("studio.explore");
            return view;
          } finally {
            WorkspaceView.hostFactory = previous;
          }
        });
    // Nothing can be created while the site file is still being read.
    await(() -> !owner.editorPanel().isBusy());
    return owner;
  }

  private WorkspaceView openDemo(Theme theme) throws Exception {
    return onEdt(() -> {
      StudioTheme.install(theme);
      var previous = WorkspaceView.hostFactory;
      StudioDesk.install();
      try {
        var view = new WorkspaceView(DemoSite.open(Path.of("demo/sites/neotrains-east")));
        view.run("studio.explore");
        return view;
      } finally {
        WorkspaceView.hostFactory = previous;
      }
    });
  }

  private static Explore explore(WorkspaceView view) {
    return find(view, Explore.class, null);
  }

  /// Opens the fold of tools that cannot run now, when there is one, so their rows are mounted.
  static void showUnavailable(Container explore) {
    var fold = find(explore, JToggleButton.class, "exploreUnavailable");
    if (fold != null && !fold.isSelected()) fold.doClick(0);
  }

  private static JLabel label(Container root, String name) {
    var found = find(root, JLabel.class, name);
    assertNotNull(found, name);
    return found;
  }

  private static JLabel labelNamed(Container root, String text) {
    var all = new ArrayList<JLabel>();
    walk(
        root,
        component -> {
          if (component instanceof JLabel label && text.equals(label.getText())) all.add(label);
        });
    return all.isEmpty() ? null : all.getFirst();
  }

  private static String text(Container root, String name) {
    var found = find(root, JTextComponent.class, name);
    assertNotNull(found, name);
    return found.getText();
  }

  /// What the rest of the workspace says, outside Explore's own rows.
  private static List<String> texts(Container root) {
    var found = new ArrayList<String>();
    if (root instanceof Explore) return found;
    if (root instanceof JLabel label && label.getText() != null) found.add(label.getText());
    if (root instanceof JTextComponent field) found.add(field.getText());
    for (var child : root.getComponents())
      if (child instanceof Container nested) found.addAll(texts(nested));
    return found;
  }

  private static void collect(Container root, Class<JButton> type, List<String> names) {
    walk(
        root,
        component -> {
          if (type.isInstance(component) && component.isVisible()) {
            var name = component.getAccessibleContext().getAccessibleName();
            if (name != null) names.add(name);
          }
        });
  }

  private static void walk(Container root, Consumer<Component> visit) {
    visit.accept(root);
    for (var child : root.getComponents()) {
      if (child instanceof Container nested) walk(nested, visit);
      else visit.accept(child);
    }
  }

  /// A press by pointer, which a disabled button still receives.
  private static void press(JButton row) {
    for (var listener : row.getMouseListeners()) {
      var at =
          new MouseEvent(
              row,
              MouseEvent.MOUSE_CLICKED,
              System.currentTimeMillis(),
              0,
              4,
              4,
              1,
              false,
              MouseEvent.BUTTON1);
      listener.mouseClicked(at);
    }
  }

  private static void await(BooleanSupplier condition) throws Exception {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
    while (System.nanoTime() < end) {
      if (onEdt(condition::getAsBoolean)) return;
      Thread.sleep(50);
    }
    throw new AssertionError("Timed out");
  }

  private static void capture(WorkspaceView owner, String state, Theme theme) {
    owner.setSize(new Dimension(960, 640));
    for (int pass = 0; pass < 3; pass++) layout(owner);
    var shot = new BufferedImage(960, 640, BufferedImage.TYPE_INT_RGB);
    var graphics = shot.createGraphics();
    try {
      graphics.setColor(StudioTheme.color("surface-panel"));
      graphics.fillRect(0, 0, 960, 640);
      owner.printAll(graphics);
    } finally {
      graphics.dispose();
    }
    try {
      var out = Files.createDirectories(Path.of("app/build/screenshots/workspace"));
      assertTrue(
          ImageIO.write(
              shot,
              "png",
              out.resolve("explore-guidance-" + state + "-" + theme.id() + ".png").toFile()));
    } catch (IOException failure) {
      throw new AssertionError(failure);
    }
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }

  private static void copy(Path from, Path to) throws IOException {
    try (var files = Files.walk(from)) {
      for (var file : files.toList()) {
        var target = to.resolve(from.relativize(file));
        if (Files.isDirectory(file)) Files.createDirectories(target);
        else Files.copy(file, target);
      }
    }
  }

  private static void addTestComponent(Path site) throws IOException {
    var lock = Json.object(Json.read(site.resolve("ae.lock")));
    var components = new LinkedHashMap<>(Json.object(lock.get("components")));
    var fixtureLock = Json.object(Json.read(TEST_EXTENSION.resolve("ae.lock")));
    var digest = (String) Json.object(fixtureLock.get("components")).get("fixture.test");
    var jar = Path.of(".ae/components", digest.substring(7) + ".jar");
    Files.createDirectories(site.resolve(jar).getParent());
    Files.copy(TEST_EXTENSION.resolve(jar), site.resolve(jar));
    components.put("fixture.test", digest);
    Files.writeString(
        site.resolve("ae.lock"),
        Json.encode(Map.of("components", components, "libraries", lock.get("libraries"))));
  }

  private static void remember(Path site, Path state, String component, String decision)
      throws IOException {
    var components = Json.object(Json.object(Json.read(site.resolve("ae.lock"))).get("components"));
    var digest = (String) components.get(component);
    if (digest == null) {
      var fixtureLock = Json.object(Json.read(TEST_EXTENSION.resolve("ae.lock")));
      digest = (String) Json.object(fixtureLock.get("components")).get(component);
    }
    Files.createDirectories(state.resolve("extension-consent"));
    Files.writeString(
        state.resolve("extension-consent/" + digest.substring(7) + ".decision"), decision + "\n");
  }
}
