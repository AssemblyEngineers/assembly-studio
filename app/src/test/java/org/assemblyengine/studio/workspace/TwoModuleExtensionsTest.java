package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.AbstractButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.extensions.ExtensionSession;
import org.assemblyengine.studio.extensions.HeldQuestion;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.extensions.StandInComponent;
import org.assemblyengine.studio.extensions.StandInModule;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.workspace.dock.PaneRegion;
import org.assemblyengine.studio.workspace.dock.PaneSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Two modules in one window: the test extension's, and the stand-in's beside it. The stand-in's id
/// sorts before the test extension's, so it comes first unless it requires the test extension.
@Timeout(60)
class TwoModuleExtensionsTest {
  private static final String FIRST = "fixture.test";
  private static final String SECOND = "fixture.aaa";
  // Looks at the test extension's marks and the stand-in's block beside them.
  private static final Camera AT_MARKS = new Camera(8, 5, 6, Math.PI, 0.3, 16);

  @TempDir Path temporary;

  private final StandIns standIns = new StandIns();
  private final List<String> asked = new ArrayList<>();

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void whatTwoModulesContributeFollowsTheOrderOfTheModules(boolean secondRequiresFirst)
      throws Exception {
    var order = secondRequiresFirst ? List.of(FIRST, SECOND) : List.of(SECOND, FIRST);
    var view = open(site(secondRequiresFirst));
    try {
      assertEquals(order, asked, "each module is asked about once, in order");
      assertEquals(order, edt(() -> loaded(view)));
      assertEquals(order, edt(() -> toolbarComponents(view)));
      assertEquals(
          order.stream().map(component -> section(component, "details")).toList(),
          edt(() -> sections(view)));
      var layers = layers(view);
      assertEquals(
          order.stream().flatMap(component -> overlays(component).stream()).toList(),
          List.copyOf(layers.keySet()));

      // What the first module adds after both have started still comes before the second's.
      edt(() -> addLate(module(view, order.getFirst())));
      var first = order.getFirst();
      var second = order.getLast();
      assertEquals(
          List.of(
              section(first, "details"),
              section(first, "late-section"),
              section(second, "details")),
          edt(() -> sections(view)));
      var expected = new ArrayList<>(overlays(first));
      expected.add(first + "/late-overlay");
      expected.addAll(overlays(second));
      assertEquals(expected, List.copyOf(layers(view).keySet()));
    } finally {
      close(view);
    }
  }

  @Test
  void aPaneTheFirstModuleAddsLateStandsBeforeTheSecondModulesPane() throws Exception {
    var view = open(site(true));
    try {
      edt(() -> addPane(module(view, SECOND)));
      edt(() -> addPane(module(view, FIRST)));
      assertEquals(
          List.of(
              "extension." + FIRST + ".status",
              "extension." + FIRST + ".late-pane",
              "extension." + SECOND + ".late-pane"),
          edt(() ->
              view.extensionPanes().inRegion(PaneRegion.RIGHT).stream()
                  .map(PaneSpec::id)
                  .filter(id -> id.startsWith("extension."))
                  .toList()));
    } finally {
      close(view);
    }
  }

  @Test
  void theSecondModuleIsAskedAboutOnlyAfterTheFirstIsAnswered() throws Exception {
    Path site = site(true);
    var open = new int[2];
    standIns.loadModule.set((name, fingerprint) -> {
      asked.add(name);
      open[0]++;
      open[1] = Math.max(open[0], open[1]);
      pumpEvents();
      open[0]--;
      return true;
    });
    var view = openAsking(site);
    try {
      assertEquals(List.of(FIRST, SECOND), asked);
      assertEquals(1, open[1], "the second question waits for the first answer");
      assertEquals(List.of(FIRST, SECOND), edt(() -> loaded(view)));
    } finally {
      close(view);
    }
  }

  @Test
  void aSavedAnswerForTheSecondModuleLoadsWhileTheFirstIsStillAskedAbout() throws Exception {
    Path site = site(true);
    allow(fingerprint(site, SECOND));
    var question = new HeldQuestion();
    standIns.loadModule.set((name, fingerprint) -> {
      asked.add(name);
      return question.ask();
    });
    var view = ExtensionUiFixture.startSite(site, preferences(), Theme.DARK, standIns).view();
    try {
      question.awaitOpen();
      await(() -> loaded(view).equals(List.of(SECOND)));
      assertEquals(List.of(SECOND), edt(() -> toolbarComponents(view)));
      question.answer();
      edt(view::extensionSession).ready().get(10, TimeUnit.SECONDS);

      // The first module loaded last and still stands first.
      assertEquals(List.of(FIRST), asked);
      assertEquals(List.of(FIRST, SECOND), edt(() -> loaded(view)));
      assertEquals(List.of(FIRST, SECOND), edt(() -> toolbarComponents(view)));
      assertEquals(
          List.of(section(FIRST, "details"), section(SECOND, "details")),
          edt(() -> sections(view)));
      var expected = new ArrayList<>(overlays(FIRST));
      expected.addAll(overlays(SECOND));
      assertEquals(expected, List.copyOf(layers(view).keySet()));
      edt(() -> module(view, FIRST).pictures(pictures(3)));
      assertEquals(3, edt(() -> pictureWidth(view, "fixture.other")));
    } finally {
      question.answer();
      close(view);
    }
  }

  @Test
  void theFirstModuleDeclinedLeavesTheSecondAskedAboutAndLoaded() throws Exception {
    standIns.loadModule.set((name, fingerprint) -> {
      asked.add(name);
      return !name.equals(FIRST);
    });
    var view = openAsking(site(true));
    try {
      assertEquals(List.of(FIRST, SECOND), asked);
      assertEquals(List.of(SECOND), edt(() -> loaded(view)));
    } finally {
      close(view);
    }
  }

  @Test
  void aFirstModuleThatFailsToStartLeavesTheOthersAskedAboutAndLoaded() throws Exception {
    Path site = site(true);
    StandInComponent.pinBroken(site, "fixture.a", List.of());
    var view = open(site);
    try {
      assertEquals(List.of("fixture.a", FIRST, SECOND), asked);
      assertEquals(List.of(FIRST, SECOND), edt(() -> loaded(view)));
    } finally {
      close(view);
    }
  }

  @Test
  void aFirstModuleWithAnUnreadableSavedAnswerLeavesTheSecondAskedAboutAndLoaded()
      throws Exception {
    Path site = site(true);
    var consent = Files.createDirectories(temporary.resolve("state/extension-consent"));
    Files.writeString(
        consent.resolve(fingerprint(site, FIRST).substring(7) + ".decision"), "nonsense\n");
    var view = open(site);
    try {
      assertEquals(List.of(SECOND), asked);
      assertEquals(List.of(SECOND), edt(() -> loaded(view)));
    } finally {
      close(view);
    }
  }

  @Test
  void stateLineAndMessageSectionsFollowTheOrderOfTheModules() throws Exception {
    var view = open(site(true));
    try {
      // The later module adds first, so arrival order is the wrong one.
      edt(() -> addSlots(module(view, SECOND)));
      edt(() -> addSlots(module(view, FIRST)));
      for (var id : List.of("state", "repair"))
        assertEquals(
            List.of(section(FIRST, id), section(SECOND, id)),
            edt(() -> beside(view, section(FIRST, id))),
            id);
    } finally {
      close(view);
    }
  }

  // A module has one toolbar group, so the two section tools here are two stand-ins'.
  @Test
  void theSectionToolsOfTwoModulesBothStandInTheRail() throws Exception {
    Path site = site(true);
    StandInComponent.pin(site, "fixture.bbb", List.of());
    var view = open(site);
    try {
      edt(() -> {
        for (var component : List.of(SECOND, "fixture.bbb"))
          assertNotNull(
              named(
                  view.view3dPane(),
                  "extension-action-" + ExtensionPresentation.actionId(component, "section")),
              component);
        return null;
      });
    } finally {
      close(view);
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void theDeclaringModulesPicturesWinAndOtherwiseTheFirstModules(boolean secondRequiresFirst)
      throws Exception {
    var view = open(site(secondRequiresFirst));
    try {
      int firstWidth = 3;
      edt(() -> module(view, FIRST).pictures(pictures(firstWidth)));
      assertEquals(firstWidth, edt(() -> pictureWidth(view, FIRST)));
      assertEquals(StandInModule.PICTURE_WIDTH, edt(() -> pictureWidth(view, SECOND)));
      // A component with no Studio part declares the kind, so neither module is its own.
      assertEquals(
          secondRequiresFirst ? firstWidth : StandInModule.PICTURE_WIDTH,
          edt(() -> pictureWidth(view, "fixture.other")));
    } finally {
      close(view);
    }
  }

  @Test
  void theWindowHearsOfTheChangedPicturesOnceATurnAndNotOnceItCloses() throws Exception {
    var view = open(site(true));
    var heard = new AtomicInteger();
    try {
      // Lets the turn that startup asked for pass before counting.
      edt(() -> null);
      var registration =
          edt(() -> {
            view.extensions().onPicturesChanged(heard::incrementAndGet);
            module(view, FIRST).pictures(pictures(3));
            var latest = module(view, FIRST).pictures(pictures(4));
            assertEquals(0, heard.get(), "no module is asked from inside its own publication");
            return latest;
          });
      edt(() -> null);
      assertEquals(1, heard.get(), "one turn's publications are told once");

      edt(() -> {
        registration.close();
        return null;
      });
      edt(() -> null);
      assertEquals(2, heard.get(), "a withdrawal is heard too");
    } finally {
      close(view);
    }
    edt(() -> null);
    assertEquals(2, heard.get(), "a closing window has no form left to update");
  }

  @Test
  void aPublicationMadeWhileTheWindowIsAskingIsHeardInALaterTurn() throws Exception {
    var view = open(site(true));
    var heard = new AtomicInteger();
    try {
      edt(() -> null);
      edt(() -> {
        view.extensions()
            .onPicturesChanged(() -> {
              if (heard.incrementAndGet() == 1) module(view, FIRST).pictures(pictures(5));
            });
        module(view, FIRST).pictures(pictures(3));
        return null;
      });
      edt(() -> null);
      edt(() -> null);
      assertEquals(2, heard.get());
    } finally {
      close(view);
    }
  }

  @Test
  void picturesPublishedWhileAModuleStartsAreThereWhenTheWindowHearsOfThem() throws Exception {
    Path site = site(false);
    StandInComponent.pinPumping(site, SECOND, List.of());
    var question = new HeldQuestion();
    standIns.loadModule.set((name, fingerprint) -> !name.equals(SECOND) || question.ask());
    var view = ExtensionUiFixture.startSite(site, preferences(), Theme.DARK, standIns).view();
    var found = new ArrayList<Boolean>();
    try {
      question.awaitOpen();
      edt(() -> {
        view.extensions()
            .onPicturesChanged(() ->
                found.add(
                    view.extensions().pictures("fixture.other", "test_span", "type").isPresent()));
        return null;
      });
      question.answer();
      edt(view::extensionSession).ready().get(10, TimeUnit.SECONDS);
      edt(() -> null);
      assertTrue(edt(() -> !found.isEmpty() && found.getLast()), () -> "heard: " + found);
    } finally {
      question.answer();
      close(view);
    }
  }

  @Test
  void aModuleThatFailsToAnswerLeavesTheOtherModulesPictures() throws Exception {
    var view = open(site(true));
    try {
      edt(() ->
          module(view, FIRST)
              .pictures(
                  new Contributions.ElementPictures() {
                    @Override
                    public boolean pictures(String kind, String member) {
                      throw new IllegalStateException("not ready");
                    }

                    @Override
                    public Optional<Contributions.Picture> picture(String element) {
                      return Optional.empty();
                    }
                  }));
      assertEquals(StandInModule.PICTURE_WIDTH, edt(() -> pictureWidth(view, FIRST)));
    } finally {
      close(view);
    }
  }

  @Test
  void theLegendsOfBothModulesAreKeyedEachUnderItsOwnSwitch() throws Exception {
    var view = open(site(true));
    try {
      var layers = layers(view);
      var key = edt(() -> paint(view.view3dPane()));
      edt(() -> {
        var colors =
            Map.of(
                FIRST + "/guide", List.of("earth-fill"),
                FIRST + "/clearance", List.of("cad-dimension", "cad-protection", "cad-snap"),
                SECOND + "/marks", List.of("cad-role-4"));
        var rows = new ArrayList<>(layers.values());
        for (int row = 0; row < rows.size(); row++) {
          var head = rows.get(row);
          int bottom =
              row + 1 < rows.size() ? rows.get(row + 1).y : head.y + head.height + head.height;
          var under =
              new Rectangle(
                  head.x, head.y + head.height, head.width, bottom - head.y - head.height);
          var id = List.copyOf(layers.keySet()).get(row);
          for (var token : colors.values().stream().flatMap(List::stream).toList())
            assertEquals(
                colors.get(id).contains(token),
                shows(key, under, StudioTheme.color(token).getRGB()),
                id + " " + token);
        }
        return null;
      });
    } finally {
      close(view);
    }
  }

  @Test
  void bothProfileSourcesAreDrawnInOneChartWithTheirOwnSeries() throws Exception {
    var view = open(site(true));
    try {
      edt(() -> {
        view.run("scene.mode-profile");
        return null;
      });
      edt(() -> null);
      // The test extension's deck over its ground, and the stand-in's line, which keeps its own
      // "Target".
      var readout = edt(() -> view.view3dPane().readoutText());
      assertTrue(readout.contains("2 profile lines, 1 band, 4 markers."), readout);
    } finally {
      close(view);
    }
  }

  @Test
  void unloadingTheSecondModuleLeavesTheFirstWorking() throws Exception {
    var view = open(site(true));
    try {
      var context = edt(() -> module(view, SECOND));
      edt(() -> {
        // What the session does to the window when a module stops, and then to its context.
        view.extensionPresentation().unmount(SECOND);
        context.close();
        return null;
      });
      assertOnlyTheFirstContributes(view);
      edt(() -> {
        view.run(ExtensionPresentation.actionId(FIRST, "greet"));
        var activity = (JLabel) named(view.elementInspector(), "fixture.test.activity");
        assertEquals("Action invocations: 1", activity.getText());
        var button =
            (AbstractButton)
                named(
                    view.view3dPane(),
                    "extension-action-" + ExtensionPresentation.actionId(FIRST, "greet"));
        button.doClick();
        assertEquals("Action invocations: 2", activity.getText());
        view.run("scene.mode-profile");
        return null;
      });
      edt(() -> null);
      var readout = edt(() -> view.view3dPane().readoutText());
      assertTrue(readout.contains("1 profile line, 1 band, 4 markers."), readout);
    } finally {
      close(view);
    }
  }

  @Test
  void aSecondModuleDisabledForNextTimeLeavesTheFirstWhenTheSiteOpensAgain() throws Exception {
    Path site = site(true);
    var first = open(site);
    try {
      var disabled = edt(() -> first.extensionSession().loadedModules().getLast().fingerprint());
      edt(() -> first.extensionSession().disable(disabled)).get(10, TimeUnit.SECONDS);
    } finally {
      close(first);
    }
    standIns.loadModule.set(null);
    var again = openAsking(site);
    try {
      assertOnlyTheFirstContributes(again);
      assertNotNull(edt(() -> named(again.elementInspector(), "fixture.test.activity")));
    } finally {
      close(again);
    }
  }

  private void assertOnlyTheFirstContributes(WorkspaceView view) throws Exception {
    assertEquals(List.of(FIRST), edt(() -> toolbarComponents(view)));
    assertEquals(List.of(section(FIRST, "details")), edt(() -> sections(view)));
    assertEquals(overlays(FIRST), List.copyOf(layers(view).keySet()));
    edt(() -> {
      assertNull(named(view.elementInspector(), "standin.details"));
      assertTrue(
          view.siteActions().actions().stream()
              .noneMatch(action -> action.id().startsWith("extension." + SECOND + ".")));
      assertTrue(view.siteActions().has(ExtensionPresentation.actionId(FIRST, "greet")));
      assertTrue(view.extensions().pictures(SECOND, "test_span", "type").isEmpty());
      return null;
    });
  }

  private Path site(boolean secondRequiresFirst) throws Exception {
    Path site = ExtensionUiFixture.copySite(temporary.resolve("site"));
    StandInComponent.pin(site, SECOND, secondRequiresFirst ? List.of(FIRST) : List.of());
    return site;
  }

  private WorkspaceView open(Path site) throws Exception {
    standIns.loadModule.set((name, fingerprint) -> {
      asked.add(name);
      return true;
    });
    return openAsking(site);
  }

  private WorkspaceView openAsking(Path site) throws Exception {
    return ExtensionUiFixture.openSite(site, preferences(), Theme.DARK, null, standIns).view();
  }

  private StudioPreferences preferences() throws Exception {
    return new StudioPreferences(temporary.resolve("state/preferences.properties"));
  }

  private static void await(Callable<Boolean> condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!edt(condition)) {
      assertTrue(System.nanoTime() < deadline, "the window never got there");
      Thread.sleep(10);
    }
  }

  private void allow(String fingerprint) throws Exception {
    var consent = Files.createDirectories(temporary.resolve("state/extension-consent"));
    Files.writeString(consent.resolve(fingerprint.substring(7) + ".decision"), "allowed\n");
  }

  private static String fingerprint(Path site, String component) throws Exception {
    var lock = Json.object(Json.read(site.resolve("ae.lock")));
    return (String) Json.object(lock.get("components")).get(component);
  }

  /// Runs the event queue for a moment, as a modal dialog does while it waits.
  private static void pumpEvents() {
    var loop = Toolkit.getDefaultToolkit().getSystemEventQueue().createSecondaryLoop();
    var timer = new Timer(500, event -> loop.exit());
    timer.setRepeats(false);
    timer.start();
    loop.enter();
  }

  private static List<String> loaded(WorkspaceView view) {
    return view.extensionSession().loadedModules().stream()
        .map(ExtensionSession.LoadedModule::name)
        .toList();
  }

  private static ModuleContext module(WorkspaceView view, String component) {
    return view.extensionSession().loadedModules().stream()
        .filter(module -> module.name().equals(component))
        .findFirst()
        .orElseThrow()
        .context();
  }

  private static List<String> toolbarComponents(WorkspaceView view) {
    return view.workspaceToolbar().extensionGroups().stream()
        .map(WorkspaceToolbar.ExtensionGroup::componentId)
        .distinct()
        .toList();
  }

  private static String section(String component, String id) {
    return "extension-inspector-" + component + "/" + id;
  }

  private static List<String> sections(WorkspaceView view) {
    return beside(view, section(FIRST, "details"));
  }

  /// The names in the slot that holds the section `name`, from the first.
  private static List<String> beside(WorkspaceView view, String name) {
    var slot = named(view.elementInspector(), name).getParent();
    return Arrays.stream(slot.getComponents()).map(Component::getName).toList();
  }

  private static List<String> overlays(String component) {
    return component.equals(FIRST)
        ? List.of(FIRST + "/guide", FIRST + "/clearance")
        : List.of(SECOND + "/marks");
  }

  private static Void addLate(ModuleContext context) {
    context.inspector(new Contributions.InspectorSection("late-section", "Late", JLabel::new));
    context.overlay(
        "late-overlay",
        () ->
            new Viewport.Overlay(
                List.of(
                    new Viewport.Line(
                        new Workspace.Point(2, 6, 4),
                        new Workspace.Point(9, 6, 4),
                        "cad-snap",
                        "stroke-selection"))));
    return null;
  }

  private static Void addSlots(ModuleContext context) {
    context.inspector(
        new Contributions.InspectorSection("state", "State", JLabel::new, true, false));
    context.inspector(
        new Contributions.InspectorSection("repair", "Repair", JLabel::new, false, true));
    return null;
  }

  private static Void addPane(ModuleContext context) {
    context.pane(new Contributions.Pane("late-pane", "Late", "right", JLabel::new));
    return null;
  }

  /// Where each layer's switch stands in the preview, from the top of the key down.
  private static Map<String, Rectangle> layers(WorkspaceView view) throws Exception {
    // A new overlay is read in a later turn, and its switch is placed after a paint.
    edt(() -> null);
    edt(() -> paint(view.view3dPane()));
    return edt(() -> {
      var pane = view.view3dPane();
      var switches = new ArrayList<JCheckBox>();
      switches(pane, switches);
      var placed = new LinkedHashMap<String, Rectangle>();
      switches.stream()
          .filter(Component::isVisible)
          .map(box ->
              Map.entry(
                  box.getName().substring("overlayLayer ".length()),
                  new Rectangle(
                      SwingUtilities.convertPoint(box.getParent(), box.getLocation(), pane),
                      box.getSize())))
          .sorted(Comparator.comparingInt(entry -> entry.getValue().y))
          .forEach(entry -> placed.put(entry.getKey(), entry.getValue()));
      return placed;
    });
  }

  private static void switches(Container container, List<JCheckBox> found) {
    for (var child : container.getComponents()) {
      if (child instanceof JCheckBox box
          && box.getName() != null
          && box.getName().startsWith("overlayLayer ")) found.add(box);
      if (child instanceof Container nested) switches(nested, found);
    }
  }

  private static BufferedImage paint(View3dPane pane) {
    pane.setSize(960, 720);
    lay(pane);
    pane.moveTo(AT_MARKS);
    var image = new BufferedImage(960, 720, BufferedImage.TYPE_INT_RGB);
    var g = image.createGraphics();
    try {
      pane.paint(g);
    } finally {
      g.dispose();
    }
    return image;
  }

  private static void lay(Container container) {
    container.doLayout();
    for (var child : container.getComponents()) if (child instanceof Container nested) lay(nested);
  }

  private static boolean shows(BufferedImage image, Rectangle area, int color) {
    var within = area.intersection(new Rectangle(image.getWidth(), image.getHeight()));
    for (int x = within.x; x < within.x + within.width; x++)
      for (int y = within.y; y < within.y + within.height; y++)
        if (image.getRGB(x, y) == color) return true;
    return false;
  }

  private static Contributions.ElementPictures pictures(int width) {
    return new Contributions.ElementPictures() {
      @Override
      public boolean pictures(String kind, String member) {
        return kind.equals("test_span") && member.equals("type");
      }

      @Override
      public Optional<Contributions.Picture> picture(String element) {
        var line =
            new Contributions.Picture.Stroke(
                List.of(
                    new Contributions.Picture.Point(0, 0),
                    new Contributions.Picture.Point(width, 1)));
        return Optional.of(new Contributions.Picture(width, 1, List.of(line)));
      }
    };
  }

  private static int pictureWidth(WorkspaceView view, String component) {
    var pictures = view.extensions().pictures(component, "test_span", "type").orElseThrow();
    return (int) pictures.apply("any").orElseThrow().width();
  }

  private static void close(WorkspaceView view) throws Exception {
    edt(() -> {
      view.dispose();
      return null;
    });
  }
}
