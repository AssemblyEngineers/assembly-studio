package org.assemblyengine.studio.shell;

import static org.assemblyengine.studio.shell.WelcomePanelTest.bounds;
import static org.assemblyengine.studio.shell.WelcomePanelTest.button;
import static org.assemblyengine.studio.shell.WelcomePanelTest.components;
import static org.assemblyengine.studio.shell.WelcomePanelTest.hasLabel;
import static org.assemblyengine.studio.shell.WelcomePanelTest.label;
import static org.assemblyengine.studio.shell.WelcomePanelTest.layout;
import static org.assemblyengine.studio.shell.WelcomePanelTest.named;
import static org.assemblyengine.studio.shell.WelcomePanelTest.panel;
import static org.assemblyengine.studio.shell.WelcomePanelTest.visible;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.settings.StudioPreferences.RecentSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Prose;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// What a builder sees first: the routes that work now, the sample, and the engine as a side note.
final class WelcomeStartRoutesTest {
  private static final Instant OPENED = Instant.parse("2026-11-18T12:45:24Z");
  private static final String SAMPLE = "openExample";
  @TempDir Path directory;

  private Path site(String name) throws Exception {
    var path = Files.createDirectories(directory.resolve(name));
    Files.writeString(path.resolve("site.ae"), "site = {}\n");
    return path;
  }

  private List<List<RecentSite>> histories() throws Exception {
    var many = new ArrayList<RecentSite>();
    for (int i = 0; i < 20; i++) many.add(new RecentSite(site("many-" + i), OPENED, false));
    return List.of(List.of(), List.of(new RecentSite(site("only"), OPENED, false)), many);
  }

  @Test
  void theSampleStaysVisibleWhetherOrNotThereAreRecentSites() throws Exception {
    for (var history : histories()) {
      var panel = panel(history, new WelcomePanelTest.Recording().withSample(), Theme.DARK);
      SwingUtilities.invokeAndWait(() -> {
        panel.setSize(960, 640);
        layout(panel);
        var sample = button(panel, SAMPLE);
        assertTrue(sample.isEnabled());
        assertTrue(visible(panel, sample));
        assertTrue(
            new Rectangle(panel.getSize()).contains(bounds(sample, panel)),
            history.size() + " recent sites leave the sample inside the window");
        var open = button(panel, "openSiteFolder");
        assertTrue(new Rectangle(panel.getSize()).contains(bounds(open, panel)));
        assertTrue(components(panel, SamplePreview.class).getFirst().getHeight() > 0);
      });
    }
  }

  @Test
  void theSampleSaysItIsOfflineRecordedAndTemporary() throws Exception {
    var actions = new WelcomePanelTest.Recording().withSample();
    var panel = panel(List.of(), actions, Theme.DARK);
    SwingUtilities.invokeAndWait(() -> {
      var text =
          components(panel, Prose.class).stream()
              .map(Prose::getText)
              .filter(item -> item.contains("recorded"))
              .findFirst()
              .orElseThrow();
      assertTrue(text.contains("offline"), text);
      assertTrue(text.contains("temporary"), text);
      var sample = button(panel, SAMPLE);
      assertEquals("Open sample", sample.getAccessibleContext().getAccessibleName());
      sample.doClick();
      assertEquals(List.of("file.open-example"), actions.ran);
    });
  }

  @Test
  void openSiteLeadsWhenThereAreNoRecentsAndTheSampleIsTheNextRoute() throws Exception {
    var panel = panel(List.of(), new WelcomePanelTest.Recording().withSample(), Theme.DARK);
    SwingUtilities.invokeAndWait(() -> {
      panel.setSize(960, 640);
      layout(panel);
      var open = button(panel, "openSiteFolder");
      var sample = button(panel, SAMPLE);
      assertEquals(Buttons.Role.PRIMARY, Buttons.role(open));
      assertEquals(Buttons.Role.SECONDARY, Buttons.role(sample));
      assertSame(open, panel.initialFocus());
      assertTrue(bounds(open, panel).y < bounds(sample, panel).y);
      assertTrue(bounds(sample, panel).y < bounds(button(panel, "startFromServer"), panel).y);
      assertTrue(
          bounds(button(panel, "startFromServer"), panel).y
              < bounds(button(panel, "openPlanDirectory"), panel).y,
          "the plan folder is the last, secondary route");
      assertEquals(Buttons.Role.QUIET, Buttons.role(button(panel, "openPlanDirectory")));
    });
  }

  @Test
  void serverRouteNamesItsDestinationAndTheCommandAndOffersNoBlankProject() throws Exception {
    var panel = panel(List.of(), new WelcomePanelTest.Recording().withSample(), Theme.DARK);
    SwingUtilities.invokeAndWait(() -> {
      var text =
          components(panel, Prose.class).stream()
              .map(Prose::getText)
              .filter(item -> item.contains("ae fetch snapshot"))
              .findFirst()
              .orElseThrow();
      assertTrue(text.contains("folder you choose"), text);
      for (var label : components(panel, JLabel.class)) {
        var shown = String.valueOf(label.getText()).toLowerCase(Locale.ROOT);
        assertFalse(shown.contains("blank"), shown);
        assertFalse(shown.contains("new project"), shown);
      }
      for (var button : components(panel, JButton.class)) {
        assertFalse(button.getText().toLowerCase(Locale.ROOT).contains("blank"));
      }
    });
  }

  @Test
  void aMissingEngineIsACalmNoteAfterTheRoutesThatWork() throws Exception {
    for (var history : histories()) {
      var actions = new WelcomePanelTest.Recording().withSample();
      actions.serverReason = "Choose an engine before fetching a region from a server.";
      var panel = panel(history, actions, Theme.DARK);
      SwingUtilities.invokeAndWait(() -> {
        panel.refreshActions(true);
        panel.setSize(960, 640);
        layout(panel);
        var choose = button(panel, "chooseEngine");
        assertEquals(Buttons.Role.SECONDARY, Buttons.role(choose));
        assertTrue(panel.initialFocus() != choose);
        var note =
            components(panel, Prose.class).stream()
                .map(Prose::getText)
                .filter(item -> item.startsWith("Without one"))
                .findFirst()
                .orElseThrow();
        for (var capability : List.of("check designs", "preview a local site", "fetch a world")) {
          assertTrue(note.contains(capability), note);
        }
        var order = order(panel);
        for (var route :
            List.of("openSiteFolder", SAMPLE, "startFromServer", "openPlanDirectory")) {
          assertTrue(
              order.indexOf(route) < order.indexOf("chooseEngine"),
              route + " comes before the engine note in focus order " + order);
        }
        assertTrue(button(panel, "openSiteFolder").isEnabled());
        assertTrue(button(panel, SAMPLE).isEnabled());
      });
    }
  }

  @Test
  void aConfiguredEngineLeavesNoNoteAndEnablesTheServerRoute() throws Exception {
    var actions = new WelcomePanelTest.Recording().withSample();
    var panel = panel(List.of(), actions, Theme.DARK);
    SwingUtilities.invokeAndWait(() -> {
      panel.refreshActions(false);
      assertNull(named(panel, JButton.class, "chooseEngine"));
      assertFalse(hasLabel(panel, "No engine found"));
      assertTrue(button(panel, "startFromServer").isEnabled());
    });
  }

  @Test
  void theEngineNoteAppearingDoesNotMoveARouteTheBuilderIsAboutToPress() throws Exception {
    for (var history : histories()) {
      var panel = panel(history, new WelcomePanelTest.Recording().withSample(), Theme.DARK);
      SwingUtilities.invokeAndWait(() -> {
        panel.setSize(960, 640);
        layout(panel);
        var before = new ArrayList<Rectangle>();
        var names = List.of("openSiteFolder", SAMPLE, "startFromServer", "openPlanDirectory");
        for (var name : names) before.add(bounds(button(panel, name), panel));
        panel.refreshActions(true);
        layout(panel);
        for (int i = 0; i < names.size(); i++) {
          assertEquals(
              before.get(i),
              bounds(button(panel, names.get(i)), panel),
              names.get(i) + " with " + history.size() + " recent sites");
        }
      });
    }
  }

  @Test
  void aFailedOpenSaysWhatToDoNextAndLeavesEveryRouteAvailable() throws Exception {
    var actions = new WelcomePanelTest.Recording().withSample();
    var panel = panel(List.of(), actions, Theme.DARK);
    SwingUtilities.invokeAndWait(() -> {
      var before = panel.initialFocus();
      panel.showFeedback(
          "Studio couldn’t open the example. You can still open a site or plan folder.");
      assertTrue(
          hasLabel(
              panel,
              "Studio couldn’t open the example. You can still open a site or plan folder."));
      assertSame(before, panel.initialFocus());
      for (var name : List.of("openSiteFolder", SAMPLE, "openPlanDirectory")) {
        assertTrue(button(panel, name).isEnabled(), name);
      }
      panel.showFeedback(null);
      assertFalse(
          hasLabel(
              panel,
              "Studio couldn’t open the example. You can still open a site or plan folder."));
    });
  }

  @Test
  void thePreviewDrawsTheBundledPictureAtEverySize() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var preview = new SamplePreview();
      for (boolean small : new boolean[] {false, true}) {
        preview.small(small);
        preview.setSize(preview.getPreferredSize());
        var image =
            new BufferedImage(preview.getWidth(), preview.getHeight(), BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        preview.paint(graphics);
        graphics.dispose();
        var colors = new HashSet<Integer>();
        for (int y = 0; y < image.getHeight(); y++)
          for (int x = 0; x < image.getWidth(); x++) colors.add(image.getRGB(x, y));
        assertTrue(colors.size() > 20, "the picture, not a plain box, is drawn: " + colors.size());
      }
      assertEquals("Sample site preview", preview.getAccessibleContext().getAccessibleName());
      assertTrue(preview.getAccessibleContext().getAccessibleDescription().contains("pavilion"));
    });
  }

  @Test
  void theBlockedServerReasonLinesUpWithTheDescriptionAndThePlanHintSharesItsRow()
      throws Exception {
    var actions = new WelcomePanelTest.Recording();
    actions.serverReason = "Choose an engine before fetching a region from a server.";
    var panel = panel(List.of(), actions, Theme.DARK);
    SwingUtilities.invokeAndWait(() -> {
      panel.refreshActions(true);
      panel.setSize(960, 640);
      layout(panel);
      layout(panel);
      var prose = components(panel, Prose.class);
      var description =
          prose.stream()
              .filter(p -> p.getText().equals(StartRoutes.SERVER_ROUTE))
              .findFirst()
              .get();
      var reason =
          prose.stream().filter(p -> p.getText().equals(actions.serverReason)).findFirst().get();
      assertEquals(bounds(description, panel).x, bounds(reason, panel).x);
      var plan = bounds(button(panel, "openPlanDirectory"), panel);
      var hint = bounds(label(panel, "Inspect a saved plan without opening a site."), panel);
      assertTrue(Math.abs(plan.getCenterY() - hint.getCenterY()) <= 1);
    });
  }

  @Test
  void theSampleKeepsItsPlaceWhenTheServerReasonAppearsBesideRecentSites() throws Exception {
    var actions = new WelcomePanelTest.Recording().withSample();
    var panel = panel(List.of(new RecentSite(site("only"), OPENED, false)), actions, Theme.DARK);
    SwingUtilities.invokeAndWait(() -> {
      panel.setSize(960, 640);
      layout(panel);
      layout(panel);
      var before = bounds(button(panel, SAMPLE), panel);

      actions.serverReason = "Choose an engine before fetching a region from a server.";
      panel.refreshActions(true);
      layout(panel);
      layout(panel);

      assertEquals(before, bounds(button(panel, SAMPLE), panel));
    });
  }

  @Test
  void captureTheStartRoutesAtTheMinimumWindowInEveryTheme() throws Exception {
    var images = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(images);
    var many = new ArrayList<RecentSite>();
    for (int i = 0; i < 12; i++) many.add(new RecentSite(site("history-" + i), OPENED, false));
    var scenes =
        Map.of(
            "first-visit", new Scene(List.of(), false),
            "first-visit-no-engine", new Scene(List.of(), true),
            "one-recent", new Scene(many.subList(0, 1), false),
            "one-recent-no-engine", new Scene(many.subList(0, 1), true),
            "many-recents", new Scene(many, false));
    for (var theme : Theme.values()) {
      for (var scene : scenes.entrySet()) {
        var image = new AtomicReference<BufferedImage>();
        var holder = new AtomicReference<WelcomePanel>();
        SwingUtilities.invokeAndWait(() -> {
          StudioTheme.install(theme);
          var actions = new WelcomePanelTest.Recording();
          if (scene.getValue().noEngine())
            actions.serverReason = "Choose an engine before fetching a region from a server.";
          holder.set(new WelcomePanel(scene.getValue().history(), actions));
        });
        holder.get().recentsReady().toCompletableFuture().get(5, TimeUnit.SECONDS);
        Thread.sleep(150);
        SwingUtilities.invokeAndWait(() -> {
          holder.get().refreshActions(scene.getValue().noEngine());
          holder.get().setSize(960, 640);
          layout(holder.get());
          layout(holder.get());
          var shot = new BufferedImage(960, 640, BufferedImage.TYPE_INT_RGB);
          var graphics = shot.createGraphics();
          holder.get().printAll(graphics);
          graphics.dispose();
          image.set(shot);
          var list = named(holder.get(), JScrollPane.class, "recentSitesScroll");
          for (var button : components(holder.get(), JButton.class)) {
            boolean inList = list != null && SwingUtilities.isDescendingFrom(button, list);
            if (!inList && visible(holder.get(), button) && button.getWidth() > 0) {
              assertTrue(
                  new Rectangle(holder.get().getSize()).contains(bounds(button, holder.get())),
                  button.getName() + " fits in " + scene.getKey() + " " + theme);
            }
          }
        });
        ImageIO.write(
            image.get(),
            "png",
            images.resolve("welcome-" + scene.getKey() + "-" + theme.id() + ".png").toFile());
      }
    }
  }

  private record Scene(List<RecentSite> history, boolean noEngine) {}

  private static boolean onEdt(BooleanSupplier read) throws Exception {
    var result = new AtomicReference<Boolean>();
    SwingUtilities.invokeAndWait(() -> result.set(read.getAsBoolean()));
    return result.get();
  }

  /// Button names in the order focus visits them.
  private static List<String> order(Component root) {
    return components(root, JButton.class).stream()
        .filter(button -> visible((Container) root, button))
        .map(JButton::getName)
        .toList();
  }
}
