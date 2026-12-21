package org.assemblyengine.studio.shell;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.EventQueue;
import java.awt.Rectangle;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.accessibility.AccessibleContext;
import javax.accessibility.AccessibleText;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.settings.StudioPreferences.RecentSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Chip;
import org.assemblyengine.studio.ui.Dates;
import org.assemblyengine.studio.ui.EmptyState;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.Prose;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class WelcomePanelTest {
  private static final Instant OPENED = Instant.parse("2026-11-18T12:45:24Z");
  private static final String NO_ENGINE =
      "Choose an engine before fetching a region from a server.";
  @TempDir Path directory;

  @Test
  void brandFollowsTheThemeOnTheBaseSurface() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var panel = new WelcomePanel(List.of(), new Recording());
      var brand = named(panel, JPanel.class, "welcomeBrand");
      var mark = components(brand, BrandMark.class).getFirst();
      var labels = components(brand, JLabel.class);
      assertEquals("Assembly Studio", labels.getFirst().getText());
      assertTrue(labels.getLast().getText().contains("to your Minecraft world."));
      for (var theme : Theme.values()) {
        StudioTheme.install(theme);
        StudioTheme.refreshTree(panel);
        var base = StudioTheme.color("surface-base");
        assertFalse(brand.isOpaque(), "the brand sits on the base, not a panel of its own");
        assertEquals(base, panel.getBackground());
        assertEquals(StudioTheme.color("text-primary"), labels.getFirst().getForeground());
        assertEquals(StudioTheme.color("text-secondary"), labels.getLast().getForeground());
        for (var label : labels) {
          assertTrue(contrast(label.getForeground(), base) >= 4.5, theme + " " + label.getText());
        }
        mark.setSize(mark.getPreferredSize());
        var image =
            new BufferedImage(mark.getWidth(), mark.getHeight(), BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        graphics.setColor(base);
        graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
        mark.paint(graphics);
        graphics.dispose();
        boolean painted = false;
        for (int y = 0; y < image.getHeight(); y++) {
          for (int x = 0; x < image.getWidth(); x++) {
            if (contrast(new Color(image.getRGB(x, y)), base) >= 3.0) painted = true;
          }
        }
        assertTrue(painted, "Brand mark should paint in " + theme);
      }
    });
  }

  @Test
  void firstRunPutsTheWorkingSiteRoutesBesideTheirConsequences() throws Exception {
    var actions = new Recording();
    var panel = panel(List.of(), actions, Theme.DARK);
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(hasLabel(panel, "Open or start a site"));
      assertTrue(hasLabel(panel, "Open a site"));
      assertTrue(hasLabel(panel, "New site from a server"));
      assertFalse(hasLabel(panel, "No engine found"));
      assertFalse(hasLabel(panel, "Recent sites"));
      assertNull(named(panel, JTextField.class, "recentSiteFilter"));
      var explanations = components(panel, Prose.class).stream().map(Prose::getText).toList();
      assertTrue(explanations.contains("Choose a folder that contains site.ae."));
      assertTrue(explanations.contains(StartRoutes.SERVER_ROUTE));
      assertTrue(hasLabel(panel, "Inspect a saved plan without opening a site."));
      var open = button(panel, "openSiteFolder");
      assertEquals(Buttons.Role.PRIMARY, Buttons.role(open));
      assertEquals(Buttons.Height.CONTROL.pixels(), open.getPreferredSize().height);
      assertTrue(open.getText().endsWith(Actions.get("file.open-site").keyText()));
      assertSame(open, panel.initialFocus());
      var server = button(panel, "startFromServer");
      assertEquals(Buttons.Role.SECONDARY, Buttons.role(server));
      assertTrue(server.getText().endsWith(Actions.get("file.start-from-server").keyText()));
      open.doClick();
      server.doClick();
      assertEquals(List.of("file.open-site", "file.start-from-server"), actions.ran);
    });
  }

  @Test
  void missingEngineBlocksOnlyTheServerRouteAndOffersAWorkingChooser() throws Exception {
    var actions = new Recording();
    actions.serverReason = NO_ENGINE;
    var panel = panel(List.of(), actions, Theme.DARK);
    SwingUtilities.invokeAndWait(() -> {
      panel.refreshActions(true);
      assertTrue(hasLabel(panel, "No engine found"));
      var choose = button(panel, "chooseEngine");
      assertSame(button(panel, "openSiteFolder"), panel.initialFocus());
      assertEquals(Buttons.Role.SECONDARY, Buttons.role(choose));
      var server = button(panel, "startFromServer");
      assertTrue(Buttons.isBlocked((AbstractButton) server));
      assertEquals(NO_ENGINE, server.getToolTipText());
      assertEquals(NO_ENGINE, server.getAccessibleContext().getAccessibleDescription());
      assertTrue(
          components(panel, Prose.class).stream().anyMatch(p -> NO_ENGINE.equals(p.getText())));
      var open = button(panel, "openSiteFolder");
      assertEquals(Buttons.Role.PRIMARY, Buttons.role(open));
      assertTrue(open.isEnabled());
      var plan = button(panel, "openPlanDirectory");
      assertEquals(Buttons.Role.QUIET, Buttons.role(plan));
      assertTrue(plan.isEnabled());
      server.doClick();
      choose.doClick();
      open.doClick();
      plan.doClick();
      assertEquals(
          List.of("language.choose-engine", "file.open-site", "file.open-plan"), actions.ran);

      actions.serverReason = null;
      panel.refreshActions(false);
      assertTrue(button(panel, "startFromServer").isEnabled());
      assertFalse(hasLabel(panel, "No engine found"));
    });
  }

  @Test
  void aWorkingEngineLeavesNoEngineProblemInTheAccessibilityTree() throws Exception {
    var actions = new Recording();
    var panel = panel(List.of(), actions, Theme.DARK);
    SwingUtilities.invokeAndWait(() -> {
      panel.refreshActions(false);
      var heard = new ArrayList<String>();
      speak(panel.getAccessibleContext(), heard);
      assertTrue(
          heard.stream().noneMatch(text -> text.contains("No engine found")), heard.toString());
      assertTrue(
          heard.stream().noneMatch(text -> text.contains("Choose engine")), heard.toString());
      assertTrue(heard.contains("Open or start a site"), "the tree is read, not empty");
      panel.refreshActions(true);
      heard.clear();
      speak(panel.getAccessibleContext(), heard);
      assertTrue(heard.stream().anyMatch(text -> text.contains("No engine found")));
      panel.refreshActions(false);
      heard.clear();
      speak(panel.getAccessibleContext(), heard);
      assertTrue(heard.stream().noneMatch(text -> text.contains("No engine found")));
    });
  }

  /// Every name and text a screen reader can reach below the context, hidden parts included.
  private static void speak(AccessibleContext context, List<String> heard) {
    if (context.getAccessibleName() != null) heard.add(context.getAccessibleName());
    if (context.getAccessibleText() != null) {
      var text = context.getAccessibleText();
      var all = text.getAtIndex(AccessibleText.SENTENCE, 0);
      if (all != null) heard.add(all);
    }
    for (int i = 0; i < context.getAccessibleChildrenCount(); i++) {
      var child = context.getAccessibleChild(i);
      if (child != null) speak(child.getAccessibleContext(), heard);
    }
  }

  @Test
  void latestRecentGetsDefaultFocusAndDatesAndStatesDescribeTheActualEntries() throws Exception {
    var ordinary = site("ordinary");
    var demo = site("recorded");
    var missing = Files.createDirectory(directory.resolve("moved"));
    var panel =
        panel(
            List.of(
                new RecentSite(ordinary, OPENED, false),
                new RecentSite(demo, OPENED.minusSeconds(86_400), true),
                new RecentSite(missing, null, false)),
            new Recording(),
            Theme.DARK);
    SwingUtilities.invokeAndWait(() -> {
      var rows = rows(panel);
      assertEquals(3, rows.size());
      assertSame(rows.getFirst(), panel.initialFocus());
      assertTrue(rows.getFirst().isFocusable());
      assertEquals(ordinary, panel.selectedRecent().site().path());
      assertNull(named(panel, JTextField.class, "recentSiteFilter"));
      assertTrue(components(rows.getFirst(), Chip.class).isEmpty());
      assertEquals("Demo", components(rows.get(1), Chip.class).getFirst().getText());
      assertTrue(
          components(rows.getLast(), Chip.class).getFirst().getToolTipText().contains("site.ae"));
      assertEquals("Locate…", button(rows.getLast(), "locateRecentSite").getText());
      var date = label(rows.getFirst(), Dates.day(OPENED));
      assertEquals(Dates.format(OPENED), date.getToolTipText());
      assertEquals(Dates.format(OPENED), date.getAccessibleContext().getAccessibleName());
      assertTrue(hasLabel(rows.getLast(), "Not recorded"));
      var path =
          components(rows.getFirst(), JLabel.class).stream()
              .filter(item -> ordinary.toString().equals(item.getToolTipText()))
              .findFirst()
              .orElseThrow();
      assertEquals(ordinary.toString(), path.getAccessibleContext().getAccessibleName());
    });
  }

  @Test
  void slowRecentDoesNotBlockADifferentRowAndCanBeRecheckedAfterFocusReturns() throws Exception {
    var offline = directory.resolve("offline");
    var healthy = directory.resolve("healthy");
    var stuck = new CompletableFuture<Boolean>();
    var good = new CompletableFuture<Boolean>();
    var retried = new CompletableFuture<Boolean>();
    var count = new AtomicInteger();
    var holder = new AtomicReference<WelcomePanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var panel =
          new WelcomePanel(
              null,
              new Recording(),
              path -> {
                var result =
                    path.equals(healthy) ? good : count.getAndIncrement() == 0 ? stuck : retried;
                return new FolderCheck(result, () -> result.cancel(false));
              });
      holder.set(panel);
      assertFalse(hasLabel(panel, "Open an existing site"));
      assertTrue(rows(panel).isEmpty());
      panel.updateRecents(
          List.of(new RecentSite(offline, OPENED, false), new RecentSite(healthy, OPENED, false)));
    });
    var panel = holder.get();
    good.complete(true);
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(button(rows(panel).getLast(), "openRecentSite").isEnabled());
      assertFalse(panel.recentsReady().toCompletableFuture().isDone());
    });
    stuck.completeExceptionally(new TimeoutException());
    panel.recentsReady().toCompletableFuture().get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      var row = rows(panel).getFirst();
      assertTrue(hasLabel(row, "Can’t reach this folder"));
      assertNull(named(row, JButton.class, "openRecentSite"));
      assertTrue(button(row, "locateRecentSite").isEnabled());
      var retry = button(row, "retryRecentSite");
      assertTrue(retry.isEnabled());
      assertEquals(Buttons.Role.PRIMARY, Buttons.role(retry));
      enter(row, "file.retry-recent-site");
      panel.retrySelectedRecent();
      assertFalse(retry.isEnabled());
      assertTrue(hasLabel(row, "Checking site folder…"));
    });
    retried.complete(true);
    SwingUtilities.invokeAndWait(
        () -> assertTrue(button(rows(panel).getFirst(), "openRecentSite").isEnabled()));
  }

  @Test
  void replacingARecentFolderCheckIgnoresTheAbandonedResult() throws Exception {
    var site = new RecentSite(directory.resolve("returning"), OPENED, false);
    var obsolete = new CompletableFuture<Boolean>();
    var replacement = new CompletableFuture<Boolean>();
    var checks = new AtomicInteger();
    var stops = new AtomicInteger();
    var holder = new AtomicReference<WelcomePanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var panel =
          new WelcomePanel(
              List.of(site),
              new Recording(),
              path -> {
                assertEquals(site.path(), path);
                // A filesystem read can still report a result after its owner stops waiting.
                var result = checks.getAndIncrement() == 0 ? obsolete : replacement;
                return new FolderCheck(result, stops::incrementAndGet);
              });
      holder.set(panel);
      panel.updateRecents(List.of());
      panel.updateRecents(List.of(site));
      assertEquals(2, checks.get());
      assertEquals(1, stops.get());
    });
    var panel = holder.get();
    obsolete.complete(false);
    SwingUtilities.invokeAndWait(() -> {
      var row = rows(panel).getFirst();
      assertTrue(hasLabel(row, "Checking site folder…"));
      assertNull(named(row, JButton.class, "locateRecentSite"));
      assertFalse(panel.recentsReady().toCompletableFuture().isDone());
    });
    replacement.complete(true);
    panel.recentsReady().toCompletableFuture().get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      var row = rows(panel).getFirst();
      assertEquals("Open " + site.path(), row.getAccessibleContext().getAccessibleName());
      assertTrue(button(row, "openRecentSite").isEnabled());
    });
  }

  @Test
  void unreadableRecentHistoryLeavesOpenSiteWhereItWasAndAcceptsLateResults() throws Exception {
    var present = site("late");
    var actions = new Recording();
    var holder = new AtomicReference<WelcomePanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var panel = new WelcomePanel(null, actions);
      holder.set(panel);
      var open = button(panel, "openSiteFolder");
      var route = open.getParent();
      panel.recentsTimedOut();
      assertTrue(
          hasLabel(panel, "Studio couldn’t read recent sites. Open a site below to continue."));
      assertSame(route, open.getParent(), "the button the message points to stays where it was");
      open.doClick();
      assertEquals(List.of("file.open-site"), actions.ran);
      panel.updateRecents(List.of(new RecentSite(present, OPENED, false)));
      assertSame(route, open.getParent());
      assertFalse(
          hasLabel(panel, "Studio couldn’t read recent sites. Open a site below to continue."));
    });
    holder.get().recentsReady().toCompletableFuture().get(5, TimeUnit.SECONDS);
  }

  @Test
  void captureRecentSiteRecoveryAtMinimumWidthInEveryTheme() throws Exception {
    var images = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(images);
    for (var theme : Theme.values()) {
      var checked = new CompletableFuture<Boolean>();
      var ready = new AtomicReference<WelcomePanel>();
      var timeout = new AtomicReference<BufferedImage>();
      var checking = new AtomicReference<BufferedImage>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var pendingHistory = new WelcomePanel(null, new Recording());
        pendingHistory.recentsTimedOut();
        timeout.set(paintRecovery(pendingHistory));
        var panel =
            new WelcomePanel(
                List.of(new RecentSite(directory.resolve("unavailable-drive"), OPENED, false)),
                new Recording(),
                path -> new FolderCheck(checked, () -> checked.cancel(false)));
        ready.set(panel);
        checking.set(paintRecovery(panel));
      });
      var panel = ready.get();
      checked.completeExceptionally(new TimeoutException());
      panel.recentsReady().toCompletableFuture().get(5, TimeUnit.SECONDS);
      var unreachable = new AtomicReference<BufferedImage>();
      SwingUtilities.invokeAndWait(() -> {
        unreachable.set(paintRecovery(panel));
        var title = label(panel, "unavailable-drive");
        assertTrue(title.getWidth() >= title.getPreferredSize().width);
      });
      ImageIO.write(
          timeout.get(),
          "png",
          images.resolve("welcome-recent-timeout-" + theme.id() + ".png").toFile());
      ImageIO.write(
          checking.get(),
          "png",
          images.resolve("welcome-recent-checking-" + theme.id() + ".png").toFile());
      ImageIO.write(
          unreachable.get(),
          "png",
          images.resolve("welcome-recent-unreachable-" + theme.id() + ".png").toFile());
    }
  }

  private static BufferedImage paintRecovery(WelcomePanel panel) {
    panel.setSize(960, 640);
    layout(panel);
    var sample = button(panel, "openExample");
    assertTrue(visible(panel, sample), "the sample stays visible in every returning state");
    assertTrue(new Rectangle(panel.getSize()).contains(bounds(sample, panel)));
    var image = new BufferedImage(panel.getWidth(), panel.getHeight(), BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    panel.printAll(graphics);
    graphics.dispose();
    return image;
  }

  @Test
  void missingSitesCanBeExpandedInspectedAndRemovedInEveryTheme() throws Exception {
    var images = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(images);
    var present = site("north-yard/existing-site");
    var gone =
        List.of(
            directory.resolve("gone-one"),
            directory.resolve("gone-two"),
            directory.resolve("gone-three"));
    for (var theme : Theme.values()) {
      var actions = new Recording();
      var history =
          List.of(
              new RecentSite(gone.get(0), OPENED, false),
              new RecentSite(present, null, false),
              new RecentSite(gone.get(1), OPENED, false),
              new RecentSite(gone.get(2), OPENED, false));
      var panel = panel(history, actions, theme);
      var shot = new AtomicReference<BufferedImage>();
      var expanded = new AtomicReference<BufferedImage>();
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(1, rows(panel).size(), "only the live site has its own row");
        var summary =
            components(panel, JPanel.class).stream()
                .filter(row -> "missingSitesRow".equals(row.getName()))
                .toList();
        assertEquals(1, summary.size());
        assertTrue(hasLabel(summary.getFirst(), "3 sites not found"));
        assertEquals(3, panel.missingSites().size());
        shot.set(paintRecovery(panel));
        var unavailableDate = label(panel, "Not recorded");
        assertNotNull(unavailableDate);
        assertTrue(
            unavailableDate.getWidth()
                >= unavailableDate
                    .getFontMetrics(unavailableDate.getFont())
                    .stringWidth("Not recorded"));
        assertNull(named(panel, JButton.class, "removeMissingSites"));
        var toggle = button(panel, "toggleMissingSites");
        assertTrue(toggle.isFocusable());
        toggle.doClick();
        assertEquals(List.of("file.toggle-missing-sites"), actions.ran);
        panel.toggleMissingSites();
        assertExpandedMissingRows(panel, gone);
        expanded.set(paintRecovery(panel));
        var removeOne = button(panel, "removeMissingSite");
        removeOne.doClick();
        assertEquals(gone.getFirst(), panel.selectedRecent().site().path());
        panel.updateRecents(history.subList(1, history.size()));
        assertEquals(gone.subList(1, gone.size()), panel.missingSites());
        button(panel, "removeMissingSites").doClick();
        assertEquals(
            List.of(
                "file.toggle-missing-sites",
                "file.remove-missing-site",
                "file.remove-missing-sites"),
            actions.ran);
        panel.updateRecents(List.of(history.get(1)));
        assertTrue(panel.missingSites().isEmpty());
        assertEquals(1, rows(panel).size());
        assertNull(named(panel, JButton.class, "removeMissingSites"));
      });
      ImageIO.write(
          shot.get(),
          "png",
          images.resolve("welcome-missing-sites-" + theme.id() + ".png").toFile());
      ImageIO.write(
          expanded.get(),
          "png",
          images.resolve("welcome-missing-sites-expanded-" + theme.id() + ".png").toFile());
    }
  }

  private static void assertExpandedMissingRows(WelcomePanel panel, List<Path> gone) {
    assertEquals(1 + gone.size(), rows(panel).size());
    for (var path : gone) {
      assertTrue(hasLabel(panel, path.toString()));
      var remove =
          components(panel, JButton.class).stream()
              .filter(button ->
                  ("Remove missing site " + path)
                      .equals(button.getAccessibleContext().getAccessibleName()))
              .findFirst()
              .orElseThrow();
      assertTrue(remove.isFocusable());
    }
  }

  @Test
  void oneMissingSiteKeepsItsOwnRowWithLocate() throws Exception {
    var panel =
        panel(
            List.of(
                new RecentSite(directory.resolve("gone-alone"), OPENED, false),
                new RecentSite(site("north-yard/existing-site"), OPENED, false)),
            new Recording(),
            Theme.DARK);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(2, rows(panel).size());
      assertNull(named(panel, JButton.class, "removeMissingSites"));
      assertNotNull(named(panel, JButton.class, "locateRecentSite"));
      assertNotNull(named(panel, JButton.class, "removeMissingSite"));
    });
  }

  @Test
  void filteringMatchesNamesAndPathsAndOffersToClearAnUnmatchedQuery() throws Exception {
    var present = site("north-yard/existing-site");
    var missing = directory.resolve("south-site");
    var panel =
        panel(
            List.of(
                new RecentSite(present, OPENED, false),
                new RecentSite(missing, null, false),
                new RecentSite(site("west-site"), null, false),
                new RecentSite(site("east-site"), null, false)),
            new Recording(),
            Theme.DARK);
    SwingUtilities.invokeAndWait(() -> {
      var filter = named(panel, JTextField.class, "recentSiteFilter");
      assertNotNull(filter);
      filter.setText("NORTH-YARD");
      assertEquals(1, rows(panel).size());
      assertEquals(present, panel.selectedRecent().site().path());
      filter.setText("south-site");
      assertEquals(1, rows(panel).size());
      assertEquals(missing, panel.selectedRecent().site().path());
      assertFalse(panel.selectedRecent().available());
      filter.setText("no-match");
      assertTrue(rows(panel).isEmpty());
      var clear = button(panel, "clearRecentFilter");
      assertNotNull(SwingUtilities.getAncestorOfClass(EmptyState.class, clear));
      assertEquals(Buttons.Role.SECONDARY, Buttons.role(clear));
      clear.doClick();
      assertEquals("", filter.getText());
      assertEquals(4, rows(panel).size());
    });
  }

  @Test
  void enterAndButtonsRunTheRegisteredOpenOrLocateActionForTheRightRow() throws Exception {
    var present = site("openable");
    var missing = directory.resolve("moved");
    var actions = new Recording();
    var panel =
        panel(
            List.of(new RecentSite(missing, OPENED, false), new RecentSite(present, null, false)),
            actions,
            Theme.DARK);
    SwingUtilities.invokeAndWait(() -> {
      var first = rows(panel).getFirst();
      var second = rows(panel).getLast();
      assertSame(first, panel.initialFocus());
      enter(first, "file.locate-recent-site");
      assertEquals(missing, panel.selectedRecent().site().path());
      enter(second, "file.open-recent-site");
      assertEquals(present, panel.selectedRecent().site().path());
      button(first, "locateRecentSite").doClick();
      assertEquals(missing, panel.selectedRecent().site().path());
      button(second, "openRecentSite").doClick();
      assertEquals(present, panel.selectedRecent().site().path());
      assertEquals(
          List.of(
              "file.locate-recent-site",
              "file.open-recent-site",
              "file.locate-recent-site",
              "file.open-recent-site"),
          actions.ran);
    });
  }

  @Test
  void recentFocusFollowsTheRowOrItsActionAndPaintsTheTokenAtBothWindowWidths() throws Exception {
    var history =
        List.of(
            new RecentSite(site("latest"), OPENED, false),
            new RecentSite(site("older"), null, false));
    for (var theme : Theme.values()) {
      var panel = panel(history, new Recording(), theme);
      SwingUtilities.invokeAndWait(() -> {
        for (int width : new int[] {960, 1440}) {
          panel.setSize(width, 640);
          layout(panel);
          var first = rows(panel).getFirst();
          var second = rows(panel).getLast();
          assertFalse(first.isOpaque());
          assertFalse(second.isOpaque());
          var reserved = second.getInsets();
          int stroke = StudioTheme.px("stroke-focus");
          assertTrue(reserved.left >= stroke);
          fireFocus(second, FocusEvent.FOCUS_GAINED);
          assertTrue(second.isOpaque());
          assertEquals(reserved, second.getInsets());
          assertEquals(StudioTheme.color("surface-selected-focus"), second.getBackground());
          assertEquals(2 * ListRows.height(), second.getHeight());
          var action = button(second, "openRecentSite");
          assertEquals(Buttons.Height.COMPACT.pixels(), action.getHeight());
          assertTrue(new Rectangle(second.getSize()).contains(bounds(action, second)));
          var image = new BufferedImage(width, panel.getHeight(), BufferedImage.TYPE_INT_RGB);
          var graphics = image.createGraphics();
          panel.printAll(graphics);
          graphics.dispose();
          var focused = bounds(second, panel);
          assertEquals(
              StudioTheme.color("focus-ring").getRGB(),
              image.getRGB(focused.x, focused.y + focused.height / 2));
          fireFocus(second, FocusEvent.FOCUS_LOST);
          assertFalse(second.isOpaque());
          fireFocus(action, FocusEvent.FOCUS_GAINED);
          assertTrue(second.isOpaque());
          fireFocus(action, FocusEvent.FOCUS_LOST);
          fireFocus(first, FocusEvent.FOCUS_GAINED);
          assertTrue(first.isOpaque());
          assertFalse(second.isOpaque());
          fireFocus(first, FocusEvent.FOCUS_LOST);
        }
      });
    }
  }

  @Test
  void shortRecentHistoryShowsEveryRowAndKeepsHelpBeneathIt() throws Exception {
    var history = new ArrayList<RecentSite>();
    for (int index = 0; index < 4; index++)
      history.add(new RecentSite(site("site-" + index), null, false));
    for (var theme : Theme.values()) {
      var panel = panel(history, new Recording(), theme);
      SwingUtilities.invokeAndWait(() -> {
        panel.setSize(960, 640);
        layout(panel);
        var scroll = named(panel, JScrollPane.class, "recentSitesScroll");
        var viewport = scroll.getViewport();
        for (var c : ((javax.swing.JComponent) scroll.getParent().getParent()).getComponents())
          System.out.println(
              "DBG "
                  + c.getClass().getSimpleName()
                  + " "
                  + c.getBounds()
                  + " vis="
                  + c.isVisible());
        assertEquals(4, rows(panel).size());
        for (var row : rows(panel)) {
          assertTrue(new Rectangle(viewport.getExtentSize()).contains(bounds(row, viewport)));
        }
        assertFalse(scroll.getVerticalScrollBar().isVisible());
        var help = named(panel, JLabel.class, "welcomeRecentHelp");
        assertTrue(bounds(help, panel).y >= bounds(scroll, panel).getMaxY());
      });
    }
  }

  @Test
  void longRecentHistoryUsesTheAvailableHeightAndScrollsKeyboardFocusWithoutHidingControls()
      throws Exception {
    var history = new ArrayList<RecentSite>();
    for (int index = 0; index < 20; index++) {
      var name = "history-entry-" + index + "-" + "long-path-".repeat(8);
      history.add(new RecentSite(index != 19 ? site(name) : directory.resolve(name), null, false));
    }
    for (var theme : Theme.values()) {
      var panel = panel(history, new Recording(), theme);
      SwingUtilities.invokeAndWait(() -> {
        panel.setSize(960, 640);
        layout(panel);
        assertControlsFit(panel);
        var scroll = named(panel, JScrollPane.class, "recentSitesScroll");
        assertTrue(scroll.getVerticalScrollBar().isVisible());
        var rows = rows(panel);
        assertEquals(history.size(), rows.size());
        for (int i = 0; i < history.size(); i++) {
          var prefix = i != 19 ? "Open " : "Unavailable site ";
          assertEquals(
              prefix + history.get(i).path(),
              rows.get(i).getAccessibleContext().getAccessibleName());
        }
        var viewport = scroll.getViewport();
        var row = rows.getLast();
        var locate = button(row, "locateRecentSite");
        int previous = viewport.getViewPosition().y;
        fireFocus(locate, FocusEvent.FOCUS_GAINED);
        assertTrue(viewport.getViewPosition().y > previous);
        var visible = new Rectangle(viewport.getExtentSize());
        assertTrue(visible.contains(bounds(row, viewport)));
        assertTrue(visible.contains(bounds(locate, viewport)));

        int compactHeight = viewport.getHeight();
        panel.setSize(1440, 900);
        layout(panel);
        assertControlsFit(panel);
        // The list also gains the lines a wider window needs less of in the routes below it.
        assertTrue(viewport.getHeight() - compactHeight >= 260);
      });
    }
  }

  private static void assertControlsFit(WelcomePanel panel) {
    for (var name :
        List.of(
            "recentSiteFilter",
            "openSiteFolder",
            "startFromServer",
            "openPlanDirectory",
            "welcomeRecentHelp")) {
      var child = named(panel, JComponent.class, name);
      assertNotNull(child);
      var bounds = bounds(child, panel);
      assertTrue(bounds.width > 0 && bounds.height > 0, name + " has visible geometry");
      assertTrue(new Rectangle(panel.getSize()).contains(bounds), name + " stays in the window");
    }
  }

  private Path site(String name) throws Exception {
    var path = Files.createDirectories(directory.resolve(name));
    Files.writeString(path.resolve("site.ae"), "site = {}\n");
    return path;
  }

  static WelcomePanel panel(List<RecentSite> history, Recording actions, Theme theme)
      throws Exception {
    var panel = new AtomicReference<WelcomePanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      panel.set(new WelcomePanel(history, actions));
    });
    panel.get().recentsReady().toCompletableFuture().get(5, TimeUnit.SECONDS);
    return panel.get();
  }

  static List<JPanel> rows(WelcomePanel panel) {
    return components(panel, JPanel.class).stream()
        .filter(row -> "recentSiteRow".equals(row.getName()))
        .toList();
  }

  private static void enter(JComponent row, String expectedAction) {
    var key =
        row.getInputMap(JComponent.WHEN_FOCUSED).get(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0));
    assertEquals(expectedAction, key);
    row.getActionMap().get(key).actionPerformed(null);
  }

  static void fireFocus(Component node, int id) {
    var event = new FocusEvent(node, id);
    for (var listener : node.getFocusListeners()) {
      if (id == FocusEvent.FOCUS_GAINED) listener.focusGained(event);
      else listener.focusLost(event);
    }
  }

  static Rectangle bounds(Component component, Container ancestor) {
    return SwingUtilities.convertRectangle(component.getParent(), component.getBounds(), ancestor);
  }

  static void layout(Container parent) {
    parent.doLayout();
    for (var child : parent.getComponents()) {
      if (child instanceof Container container) layout(container);
    }
  }

  static JButton button(Container root, String name) {
    var found = named(root, JButton.class, name);
    assertNotNull(found, name);
    return found;
  }

  static <T extends Component> T named(Container root, Class<T> type, String name) {
    return components(root, type).stream()
        .filter(item -> name.equals(item.getName()))
        .findFirst()
        .orElse(null);
  }

  static JLabel label(Container root, String text) {
    return components(root, JLabel.class).stream()
        .filter(item -> text.equals(item.getText()) && visible(root, item))
        .findFirst()
        .orElse(null);
  }

  static boolean hasLabel(Container root, String text) {
    return label(root, text) != null;
  }

  static boolean visible(Container root, Component child) {
    for (var node = child; node != root; node = node.getParent())
      if (!node.isVisible()) return false;
    return true;
  }

  static <T extends Component> List<T> components(Component root, Class<T> type) {
    var found = new ArrayList<T>();
    if (type.isInstance(root)) found.add(type.cast(root));
    if (root instanceof Container container) {
      for (var child : container.getComponents()) found.addAll(components(child, type));
    }
    return found;
  }

  private static double contrast(Color first, Color second) {
    double a = luminance(first);
    double b = luminance(second);
    return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
  }

  private static double luminance(Color color) {
    return 0.2126 * linear(color.getRed())
        + 0.7152 * linear(color.getGreen())
        + 0.0722 * linear(color.getBlue());
  }

  private static double linear(int component) {
    double value = component / 255.0;
    return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
  }

  static final class Recording implements ActionContext {
    final List<String> ran = new ArrayList<>();
    final SiteActions site = new SiteActions();
    String serverReason;

    /// Offers the sample, as the Welcome window does, so routes that need it can be seen.
    Recording withSample() throws Exception {
      if (site.has(WelcomePanel.OPEN_EXAMPLE)) return this;
      Runnable register =
          () ->
              site.register(
                  SiteActions.SiteAction.of(
                          WelcomePanel.OPEN_EXAMPLE,
                          "Open sample",
                          () -> ran.add(WelcomePanel.OPEN_EXAMPLE))
                      .withKeys("shift meta E", "shift ctrl E")
                      .inMenu("File"));
      if (EventQueue.isDispatchThread()) register.run();
      else SwingUtilities.invokeAndWait(register);
      return this;
    }

    @Override
    public SiteActions siteActions() {
      // The Welcome window always registers the sample, so every fixture offers it too.
      try {
        withSample();
      } catch (Exception failure) {
        throw new IllegalStateException(failure);
      }
      return site;
    }

    @Override
    public void run(String id) {
      ran.add(id);
    }

    @Override
    public String unavailableReason(String id) {
      return id.equals("file.start-from-server") ? serverReason : null;
    }

    @Override
    public String commandLine(String id) {
      return null;
    }

    @Override
    public void status(String text) {}
  }
}
