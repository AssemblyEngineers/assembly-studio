package org.assemblyengine.studio.shell;

import static org.assemblyengine.studio.shell.WelcomePanelTest.button;
import static org.assemblyengine.studio.shell.WelcomePanelTest.components;
import static org.assemblyengine.studio.shell.WelcomePanelTest.hasLabel;
import static org.assemblyengine.studio.shell.WelcomePanelTest.layout;
import static org.assemblyengine.studio.shell.WelcomePanelTest.rows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.FocusEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.ConvertedWorld;
import org.assemblyengine.studio.settings.StudioPreferences.RecentSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Returning builders: recent sites lead, stay distinguishable, and stay put while folders are
/// checked.
final class WelcomeRecentSitesTest {
  private static final Instant OPENED = Instant.parse("2026-11-18T12:45:24Z");
  @TempDir Path directory;

  private RecentSite site(String relative) throws Exception {
    var path = Files.createDirectories(directory.resolve(relative));
    Files.writeString(path.resolve("site.ae"), "site = {}\n");
    return new RecentSite(path, OPENED, false);
  }

  @Test
  void recentSitesLeadAndFocusStartsOnTheLatest() throws Exception {
    var history = List.of(site("a/latest"), site("b/older"));
    var panel = WelcomePanelTest.panel(history, new WelcomePanelTest.Recording(), Theme.DARK);
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(hasLabel(panel, "Recent sites"));
      assertSame(rows(panel).getFirst(), panel.initialFocus());
    });
  }

  @Test
  void sitesWithTheSameFolderNameShowTheFolderAboveAndTheTailOfTheirPath() throws Exception {
    var history = List.of(site("client-a/pavilion"), site("client-b/pavilion"));
    var panel = WelcomePanelTest.panel(history, new WelcomePanelTest.Recording(), Theme.DARK);
    SwingUtilities.invokeAndWait(() -> {
      panel.setSize(960, 640);
      layout(panel);
      var titles =
          components(panel, JLabel.class).stream()
              .map(JLabel::getText)
              .filter(text -> text != null && text.startsWith("pavilion"))
              .toList();
      assertEquals(List.of("pavilion (client-a)", "pavilion (client-b)"), titles);
      var paths =
          components(panel, TailLabel.class).stream().map(JLabel::getText).distinct().toList();
      assertEquals(2, paths.size());
      assertTrue(paths.stream().allMatch(text -> text.endsWith("pavilion")), paths.toString());
    });
  }

  /// A folder check answers through a future, so the panel is built before any folder answers.
  @Test
  void aFolderThatHasNotAnsweredShowsItIsChecking() throws Exception {
    var never = new CompletableFuture<Boolean>();
    var history = new ArrayList<RecentSite>();
    for (int i = 0; i < 20; i++) history.add(site("slow-" + i));
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var panel =
          new WelcomePanel(
              history, new WelcomePanelTest.Recording(), path -> new FolderCheck(never, () -> {}));
      panel.setSize(960, 640);
      layout(panel);
      assertTrue(hasLabel(rows(panel).getFirst(), "Checking site folder…"));
      assertNull(WelcomePanelTest.named(panel, JButton.class, "openRecentSite"));
    });
  }

  @Test
  void aCheckFinishingElsewhereLeavesKeyboardFocusOnTheControlItWasOn() throws Exception {
    var first = site("first");
    var second = site("second");
    var gone = new RecentSite(directory.resolve("gone"), OPENED, false);
    var results = new HashMap<Path, CompletableFuture<Boolean>>();
    var focused = new ArrayList<JComponent>();
    var holder = new AtomicReference<WelcomePanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var panel =
          new WelcomePanel(
              List.of(first, second, gone),
              new WelcomePanelTest.Recording(),
              path ->
                  new FolderCheck(
                      results.computeIfAbsent(path, ignored -> new CompletableFuture<>()),
                      () -> {}),
              focused::add);
      holder.set(panel);
    });
    var panel = holder.get();
    results.get(first.path()).complete(true);
    results.get(second.path()).complete(true);
    SwingUtilities.invokeAndWait(() -> {
      var row = rows(panel).get(1);
      var open = button(row, "openRecentSite");
      WelcomePanelTest.fireFocus(open, FocusEvent.FOCUS_GAINED);
      focused.clear();
    });
    results.get(gone.path()).complete(false);
    SwingUtilities.invokeAndWait(() -> {
      var row = rows(panel).get(1);
      assertEquals(1, focused.size(), "focus is placed once");
      assertSame(button(row, "openRecentSite"), focused.getFirst());
      assertEquals("Open " + second.path(), row.getAccessibleContext().getAccessibleName());
    });
  }

  @Test
  void aMissingFolderOffersLocateAndRemoveAndAnUnreachableOneLocateAndRetry() throws Exception {
    var missing = new RecentSite(directory.resolve("moved"), OPENED, false);
    var offline = new RecentSite(directory.resolve("offline"), OPENED, false);
    var holder = new AtomicReference<WelcomePanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      holder.set(
          new WelcomePanel(
              List.of(missing, offline),
              new WelcomePanelTest.Recording(),
              path -> {
                var result = new CompletableFuture<Boolean>();
                if (path.equals(missing.path())) result.complete(false);
                else result.completeExceptionally(new IOException("offline"));
                return new FolderCheck(result, () -> {});
              }));
    });
    holder.get().recentsReady().toCompletableFuture().get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      var rows = rows(holder.get());
      button(rows.get(0), "locateRecentSite");
      button(rows.get(0), "removeMissingSite");
      button(rows.get(1), "locateRecentSite");
      button(rows.get(1), "retryRecentSite");
      assertNull(WelcomePanelTest.named(rows.get(1), JButton.class, "removeMissingSite"));
    });
  }

  /// The folder is there and readable: looking elsewhere or reading again changes nothing, so the
  /// row offers only removal.
  @Test
  void aConvertedFolderSaysSoInItsRowAndOffersOnlyRemove() throws Exception {
    var converted = ConvertedWorld.convert(directory.resolve("hall"));
    var panel =
        WelcomePanelTest.panel(
            List.of(new RecentSite(converted, OPENED, false)),
            new WelcomePanelTest.Recording(),
            Theme.DARK);
    SwingUtilities.invokeAndWait(() -> {
      var row = rows(panel).getFirst();
      assertTrue(hasLabel(row, "Needs a newer Studio"));
      button(row, "removeMissingSite");
      assertNull(WelcomePanelTest.named(row, JButton.class, "locateRecentSite"));
      assertNull(WelcomePanelTest.named(row, JButton.class, "retryRecentSite"));
    });
  }
}
