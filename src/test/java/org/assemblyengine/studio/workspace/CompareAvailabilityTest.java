package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.SwingUtilities;
import javax.swing.event.MenuEvent;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.FindActionProbe;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.plan.PlanTestHooks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Compare plans gives one answer on its History button, its Plan menu item, its Find action row
/// and at dispatch, as a site gains and loses plans. Each surface is pressed as a person presses
/// it, never through `view.run`.
class CompareAvailabilityTest {
  private static final String COMPARE = "plan.compare";
  private static final String BOX = "p-49bcd844612d72ac";
  private static final String STAGED = "p-e97e74ba688be2ce";
  private static final Path FIXTURES = Path.of("app/src/test/resources/contracts/plan-directory");
  private static final Path SAMPLE = Path.of("demo/sites/neotrains-east").toAbsolutePath();
  private static final String NONE = "No saved plans yet.";
  private static final String ONE = "One saved plan.";

  @TempDir Path directory;
  private final List<WorkspaceView> opened = new ArrayList<>();

  @AfterEach
  void close() throws Exception {
    for (var view : opened) edt(view::dispose);
    StudioPreferences.flushPendingWrites();
  }

  @Test
  void everySurfaceAgreesAsPlansGoFromNoneToTwoAndBack() throws Exception {
    var site = createSite();
    var view = open(DemoSite.openLocal(site));
    var plans = site.resolve(".ae/plans");

    assertBlocked(view, NONE);
    assertTrue(reasonOf(view).contains("Create a plan"), "says how to create the first plan");

    copy(BOX, "one-box", plans);
    refresh(view);
    awaitBlocked(view, ONE);
    assertTrue(reasonOf(view).contains("Create another plan"), "says what a second allows");

    copy(STAGED, "staged", plans);
    refresh(view);
    awaitReady(view);
    pressEachReadySurfaceAndCloseTheComparison(view);

    delete(plans.resolve(STAGED));
    refresh(view);
    awaitBlocked(view, ONE);
  }

  @Test
  void aChoiceDuringARefreshIsCheckedAgainWhenItRuns() throws Exception {
    var site = createSite();
    var plans = site.resolve(".ae/plans");
    copy(BOX, "one-box", plans);
    copy(STAGED, "staged", plans);
    var standIns = new StandIns();
    var view = open(DemoSite.openLocal(site), standIns);
    awaitReady(view);

    // Find action lists Compare as ready, then the site loses a plan before Enter.
    var find = edt(() -> FindActionProbe.search(view, "Compare plans"));
    assertEquals(COMPARE, edt(find::first));
    var catalogs = new LinkedBlockingQueue<Runnable>();
    edt(() -> standIns.catalog.set(catalogs::add));
    delete(plans.resolve(STAGED));
    edt(view::refreshArtifacts);
    var read = catalogs.poll(10, TimeUnit.SECONDS);
    assertNotNull(read, "the site read");
    edt(() -> {
      // Until the read arrives, every surface still gives the last answer it read.
      assertNull(view.unavailableReason(COMPARE));
      assertTrue(Buttons.acts(compareButton(view)));
      read.run();
      standIns.catalog.set(Runnable::run);
      find.enter();
      assertNull(view.activeComparison(), "the stale row must not open a comparison");
      assertTrue(view.statusBar().message().startsWith(ONE), view.statusBar().message());
    });
    awaitBlocked(view, ONE);
  }

  @Test
  void aRemovedPlanClearsItsChoiceInAnOpenComparison() throws Exception {
    var site = createSite();
    var plans = site.resolve(".ae/plans");
    copy(BOX, "one-box", plans);
    copy(STAGED, "staged", plans);
    var view = open(DemoSite.openLocal(site));
    awaitReady(view);
    edt(() -> compareButton(view).doClick(0));
    var comparison = edt(view::activeComparison);
    assertNotNull(comparison);
    @SuppressWarnings("unchecked")
    var left = (JComboBox<String>) find(comparison, "planComparisonA");
    @SuppressWarnings("unchecked")
    var right = (JComboBox<String>) find(comparison, "planComparisonB");
    await(left::isEnabled, "the comparison pickers");
    edt(() -> {
      var destination = (String) right.getSelectedItem();
      assertNotNull(destination, "the plan selected in History is the destination");
      left.setSelectedItem(destination.equals(BOX) ? STAGED : BOX);
    });
    var details = (JTextComponent) find(comparison, "planComparisonDetails");
    await(() -> details.getText().contains("Cells by kind"), "the compared pair");
    var removed = edt(() -> (String) left.getSelectedItem());

    delete(plans.resolve(removed));
    refresh(view);
    await(
        () -> left.getItemCount() == 2 && left.getSelectedItem() == null,
        "the removed plan to leave its choice");
    assertNotNull(edt(() -> view.unavailableReason(PlanTestHooks.COMPARE_SWAP)));
  }

  @Test
  void theRecordedSampleOffersNoCompareOnAnySurfaceAndALocalSiteKeepsItsAnswer() throws Exception {
    var site = createSite();
    var local = open(DemoSite.openLocal(site));
    assertBlocked(local, NONE);

    var sample = open(DemoSite.open(SAMPLE));
    edt(() -> {
      sample.run("studio.plan-history");
      assertFalse(compareButton(sample).isVisible(), "History offers no Compare");
      assertFalse(compareButton(sample).explanation().isVisible());
      assertNull(menuItem(MenuBars.build(sample), COMPARE), "the Plan menu offers no Compare");
      assertNotEquals(COMPARE, FindActionProbe.search(sample, "Compare plans").first());
      for (var id : List.of(CommandFlow.PLAN, CommandFlow.RENDER)) {
        var key = Actions.get(id).keyStroke();
        assertNotEquals(
            id,
            sample.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).get(key),
            id + " has no shortcut in a recorded site");
        assertNull(menuItem(MenuBars.build(sample), id), id);
      }
    });

    // Switching back finds the local site's own answer on every surface.
    assertBlocked(local, NONE);
    assertRenderAgrees(local);
  }

  /// Render's shortcut, menu item and Find action row say the same thing in a site that has no plan
  /// to render.
  private static void assertRenderAgrees(WorkspaceView view) throws Exception {
    edt(() -> {
      var reason = view.unavailableReason(CommandFlow.RENDER);
      assertNotNull(reason, "a site with no plans has nothing to render");
      var key = Actions.get(CommandFlow.RENDER).keyStroke();
      assertEquals(
          CommandFlow.RENDER, view.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).get(key));
      view.getActionMap()
          .get(CommandFlow.RENDER)
          .actionPerformed(new ActionEvent(view, ActionEvent.ACTION_PERFORMED, CommandFlow.RENDER));
      assertEquals(reason, view.statusBar().message());
      var item = menuItem(MenuBars.build(view), CommandFlow.RENDER);
      assertFalse(item.isEnabled());
      assertTrue(item.getAccessibleContext().getAccessibleDescription().startsWith(reason));
      var find = FindActionProbe.search(view, "Render…");
      assertEquals(CommandFlow.RENDER, find.first());
      assertTrue(find.firstRowText().stream().anyMatch(text -> text.contains(reason)));
    });
  }

  /// Presses the History button, the Plan menu item and the Find action row in turn. Each opens the
  /// comparison, which is closed before the next.
  private static void pressEachReadySurfaceAndCloseTheComparison(WorkspaceView view)
      throws Exception {
    List<Runnable> presses =
        List.of(
            () -> compareButton(view).doClick(0),
            () -> {
              var item = openPlanMenu(view);
              assertTrue(item.isEnabled());
              item.doClick(0);
            },
            () -> FindActionProbe.search(view, "Compare with another plan").enter());
    for (var press : presses) {
      edt(() -> {
        assertNull(view.activeComparison());
        press.run();
        var comparison = view.activeComparison();
        assertNotNull(comparison, view.statusBar().message());
        comparison.dismiss();
      });
    }
  }

  private static void assertBlocked(WorkspaceView view, String reason) throws Exception {
    edt(() -> {
      showHistory(view);
      var full = view.unavailableReason(COMPARE);
      assertNotNull(full);
      assertTrue(full.startsWith(reason), full);

      var button = compareButton(view);
      assertTrue(button.isVisible(), "a blocked Compare keeps its place");
      assertFalse(Buttons.acts(button));
      assertEquals(full, button.getAccessibleContext().getAccessibleDescription());
      var explanation = button.explanation();
      assertTrue(explanation.isVisible(), "History says what Compare needs");
      assertEquals(full, explanation.getText());

      var item = openPlanMenu(view);
      assertFalse(item.isEnabled());
      assertTrue(
          item.getAccessibleContext().getAccessibleDescription().startsWith(full),
          item.getAccessibleContext().getAccessibleDescription());

      for (var query : List.of("Compare plans", "Compare with another plan")) {
        var find = FindActionProbe.search(view, query);
        assertEquals(COMPARE, find.first(), query);
        assertTrue(find.firstRowText().stream().anyMatch(text -> text.contains(full)), query);
        find.enter();
        assertNull(view.activeComparison());
        assertEquals(full, view.statusBar().message());
      }
    });
  }

  private static void awaitBlocked(WorkspaceView view, String reason) throws Exception {
    await(
        () -> {
          var shown = compareButton(view).getAccessibleContext().getAccessibleDescription();
          return !Buttons.acts(compareButton(view)) && shown != null && shown.startsWith(reason);
        },
        "Compare to say: " + reason);
    assertBlocked(view, reason);
  }

  private static void awaitReady(WorkspaceView view) throws Exception {
    edt(() -> showHistory(view));
    await(() -> Buttons.acts(compareButton(view)), "Compare to be ready");
    edt(() -> {
      assertNull(view.unavailableReason(COMPARE));
      assertFalse(compareButton(view).explanation().isVisible());
      assertTrue(openPlanMenu(view).isEnabled());
      var find = FindActionProbe.search(view, "Compare plans");
      assertEquals(COMPARE, find.first());
    });
  }

  private static String reasonOf(WorkspaceView view) throws Exception {
    return edt(() -> view.unavailableReason(COMPARE));
  }

  private static void showHistory(WorkspaceView view) {
    var item = menuItem(MenuBars.build(view), "studio.plan-history");
    assertNotNull(item);
    item.doClick(0);
  }

  private static JMenuItem openPlanMenu(WorkspaceView view) {
    var bar = MenuBars.build(view);
    for (int index = 0; index < bar.getMenuCount(); index++) {
      var menu = bar.getMenu(index);
      if (!"Plan".equals(menu.getText())) continue;
      // Opening a menu reads every item's answer again, as a person's click does.
      for (var listener : menu.getMenuListeners()) listener.menuSelected(new MenuEvent(menu));
      return menuItem(menu, COMPARE);
    }
    throw new AssertionError("no Plan menu");
  }

  private static JMenuItem menuItem(JMenuBar bar, String id) {
    for (int index = 0; index < bar.getMenuCount(); index++) {
      var found = menuItem(bar.getMenu(index), id);
      if (found != null) return found;
    }
    return null;
  }

  private static JMenuItem menuItem(JMenu menu, String id) {
    for (var part : menu.getMenuComponents()) {
      if (part instanceof JMenu nested) {
        var found = menuItem(nested, id);
        if (found != null) return found;
      } else if (part instanceof JMenuItem item
          && id.equals(item.getClientProperty("studio.actionId"))) return item;
    }
    return null;
  }

  private static StudioKit.Command compareButton(WorkspaceView view) {
    return (StudioKit.Command) find(view, COMPARE);
  }

  /// Finds a component by name whether or not it is showing, since a hidden one counts too.
  private static Component find(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container nested) {
        var found = find(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private Path createSite() throws Exception {
    var site = Files.createDirectory(directory.resolve("site-" + opened.size()));
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    return site.toRealPath();
  }

  private static void copy(String id, String fixture, Path plans) throws Exception {
    var source = FIXTURES.resolve(fixture).resolve(".ae/plans").resolve(id);
    var target = plans.resolve(id);
    try (var paths = Files.walk(source)) {
      for (var file : paths.toList()) {
        var destination = target.resolve(source.relativize(file).toString());
        if (Files.isDirectory(file)) Files.createDirectories(destination);
        else Files.copy(file, destination);
      }
    }
  }

  private static void delete(Path tree) throws Exception {
    try (var paths = Files.walk(tree)) {
      for (var file : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
    }
  }

  private static void refresh(WorkspaceView view) throws Exception {
    edt(view::refreshArtifacts);
  }

  /// Answered before the site opens, so a run on a real display is not left with the question.
  private StudioPreferences untrusted(DemoSite site) throws IOException {
    var preferences =
        new StudioPreferences(directory.resolve("state").resolve("preferences.properties"));
    preferences.setSiteTrust(site.root(), false);
    return preferences;
  }

  private WorkspaceView open(DemoSite site) throws Exception {
    var preferences = untrusted(site);
    return open(site, opening -> WorkspaceView.of(opening).preferences(preferences).build());
  }

  private WorkspaceView open(DemoSite site, StandIns standIns) throws Exception {
    var preferences = untrusted(site);
    return open(
        site,
        opening -> {
          var mutations = new MutationRuns();
          return WorkspaceView.of(opening)
              .preferences(preferences)
              .mutationRuns(mutations)
              .prompts(standIns.prompts())
              .deliveries(standIns.deliveries())
              .build();
        });
  }

  private WorkspaceView open(DemoSite site, Function<DemoSite, WorkspaceView> build)
      throws Exception {
    var view =
        edt(() -> {
          StudioTheme.install(Theme.LIGHT);
          var previous = WorkspaceView.hostFactory;
          StudioDesk.install();
          try {
            return build.apply(site);
          } finally {
            WorkspaceView.hostFactory = previous;
          }
        });
    opened.add(view);
    await(() -> !view.loading(), "the site to open");
    edt(() -> {
      view.stopWatchingSiteForTest();
    });
    return view;
  }

  private static void await(BooleanSupplier ready, String description) throws Exception {
    var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
    while (System.nanoTime() < deadline) {
      if (edt(ready::getAsBoolean)) return;
      Thread.sleep(20);
    }
    throw new AssertionError("Timed out waiting for " + description);
  }

  private static void edt(Runnable action) throws Exception {
    edt(() -> {
      action.run();
      return null;
    });
  }

  private static <T> T edt(Callable<T> action) throws Exception {
    var task = new FutureTask<>(action);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }
}
