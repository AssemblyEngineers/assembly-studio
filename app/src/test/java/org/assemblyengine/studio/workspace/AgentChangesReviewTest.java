package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.shapes.AddressFixtures.areas;
import static org.assemblyengine.studio.shapes.AddressFixtures.height;
import static org.assemblyengine.studio.shapes.AddressFixtures.reply;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.formdev.flatlaf.util.UIScale;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import javax.swing.AbstractButton;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JViewport;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.checkpoint.FileChange;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Proposal.FileDecision;
import org.assemblyengine.studio.proposal.Review.FileDiff;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.shapes.DesignAddress;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.workspace.dock.PaneLayout;
import org.assemblyengine.studio.workspace.editor.EditorTestHooks;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.assemblyengine.studio.workspace.review.ReviewTestHooks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/// What an agent's changes look like to review, and what the decision leaves behind: one screen for
/// the changes whether it opens first or again after Command Z, listed by address, kept or undone
/// in one vocabulary, with the builder's element and address still where they were.
class AgentChangesReviewTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final Path CHANGES = ROOT.resolve("demo/changes/neotrains-east");
  private static final String BEFORE_CELLS = ".ae/scene/cells/" + "aa".repeat(32) + ".json";
  private static final String AFTER_CELLS = ".ae/scene/cells/" + "bb".repeat(32) + ".json";
  private static final String GATE =
      "block deck {\n  box = [0, 0, 0]\n}\nblock rail {\n  box = [1, 1, 1]\n}\n";
  private static final String MOVED = "# The agent moved the area\n" + GATE;
  private static final ShapeId AREA = new ShapeId("areas", 0, "box");
  private static final String MOVE = "Area 1 moved 1 block east (min 96 → 97, max 106 → 107)";

  @TempDir Path temp;
  private Path site;
  private StudioPreferences preferences;
  private WorkspaceView view;
  private final AtomicReference<String> cellsPath = new AtomicReference<>(BEFORE_CELLS);
  // Where the engine says the area is: the agent's edit moves it, as the files it wrote would.
  private final AtomicReference<Span> area = new AtomicReference<>(span(96, 106));
  private final AtomicBoolean checking = new AtomicBoolean();
  // While set, the engine's answers about members wait for it, as a slow check would make them.
  private final AtomicReference<CompletableFuture<Void>> held = new AtomicReference<>();
  // What the last question about members that found `held` set is waiting for.
  private final AtomicReference<CompletableFuture<Void>> asked = new AtomicReference<>();

  private static Span span(long x0, long x1) {
    return new Span(new Point(x0, 63, -38), new Point(x1, 66, -30));
  }

  private final ReviewTestHooks.AddressSource source =
      new ReviewTestHooks.AddressSource() {
        @Override
        public List<LanguageServer.Element> elements() {
          return List.of(
              new LanguageServer.Element("gate", "earthwork", "earthworks", "gate.ae", 0, 6, null));
        }

        @Override
        public Optional<String> snapshot() {
          return Optional.of("snapshot");
        }

        @Override
        public boolean ready() {
          return !checking.get();
        }

        @Override
        public boolean checking() {
          return checking.get();
        }

        @Override
        public CompletableFuture<WorkspaceClient.Members> members(
            LanguageServer.Element element, String snapshot) {
          var answer = reply("gate", areas(area.get()));
          var wait = held.get();
          if (wait != null) asked.set(wait);
          return wait == null
              ? CompletableFuture.completedFuture(answer)
              : wait.thenApply(ignored -> answer);
        }
      };

  @BeforeEach
  void open() throws Exception {
    site = Files.createDirectories(temp.resolve("gate")).toRealPath();
    write("site.ae", "site gate {\n  language = 1\n}\n");
    write("gate.ae", GATE);
    Files.createDirectories(site.resolve(".ae/scene/cells"));
    Files.copy(CHANGES.resolve("before.json"), site.resolve(BEFORE_CELLS));
    Files.copy(CHANGES.resolve("after.json"), site.resolve(AFTER_CELLS));
    preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    preferences.setSiteTrust(site, false);
    openWindow(Theme.DARK);
  }

  private void openWindow(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      view =
          WorkspaceView.of(DemoSite.openLocal(site))
              .changeTheme(next -> {})
              .preferences(preferences)
              .build();
      proposals(view.proposals()).cellsForTest(cellsPath::get);
      proposals(view.proposals()).noticeForTest(text -> {});
      proposals(view.proposals()).confirmationForTest((plan, unsaved) -> true);
      proposals(view.proposals()).addressesForTest(source);
      view.view3dPane().setSize(800, 520);
    });
    WorkspaceTestSupport.awaitLoaded(view);
    until(() -> proposals(view.proposals()).proposal() != null);
  }

  @AfterEach
  void close() throws Exception {
    SwingUtilities.invokeAndWait(view::dispose);
  }

  private void write(String path, String text) throws IOException {
    var file = site.resolve(path);
    Files.createDirectories(file.getParent());
    Files.writeString(file, text, StandardCharsets.UTF_8);
  }

  private String read(String path) throws IOException {
    return Files.readString(site.resolve(path), StandardCharsets.UTF_8);
  }

  private interface Condition {
    boolean holds() throws Exception;
  }

  private void until(Condition condition) throws Exception {
    long deadline = System.nanoTime() + 60_000_000_000L;
    while (!ui(
        () -> {
          try {
            return condition.holds();
          } catch (Exception e) {
            throw new AssertionError(e);
          }
        })) {
      if (System.nanoTime() > deadline)
        throw new AssertionError("The condition never held. Status: " + statusText());
      Thread.sleep(5);
    }
  }

  private <T> T ui(java.util.function.Supplier<T> read) throws Exception {
    var out = new AtomicReference<T>();
    SwingUtilities.invokeAndWait(() -> out.set(read.get()));
    return out.get();
  }

  private void run(String id) throws Exception {
    SwingUtilities.invokeAndWait(() -> view.run(id));
  }

  private String statusText() throws Exception {
    return ui(() -> {
      var text = new StringBuilder();
      texts(view.statusBar(), text);
      return text.toString();
    });
  }

  private static void texts(Component root, StringBuilder text) {
    if (root instanceof JLabel label && label.getText() != null && !label.getText().isEmpty())
      text.append(label.getText()).append(" | ");
    if (root instanceof Container container)
      for (var child : container.getComponents()) texts(child, text);
  }

  private static void all(Component root, Predicate<Component> keep, List<Component> into) {
    if (keep.test(root)) into.add(root);
    if (root instanceof Container container)
      for (var child : container.getComponents()) all(child, keep, into);
  }

  private static void layout(Component component) {
    component.invalidate();
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }

  private static boolean showsText(Component root, String text) {
    var found = new ArrayList<Component>();
    all(
        root,
        c ->
            (c instanceof JLabel label && text.equals(label.getText()))
                || (c instanceof JTextComponent area && text.equals(area.getText())),
        found);
    return !found.isEmpty();
  }

  /// Lays a tree out again until nothing moves, as a window does through revalidation: wrapped text
  /// takes its height from a width the pass before gave it, and a width passes down one level of
  /// nesting at a time, so a picture or a check after one or two passes sees a stale height. A pass
  /// count that never ends is a layout that never settles.
  private static void settle(Component root) {
    String last = "";
    for (int pass = 0; pass < 12; pass++) {
      layout(root);
      var parts = new ArrayList<Component>();
      all(root, c -> true, parts);
      var now = new StringBuilder();
      for (var part : parts) now.append(part.getBounds()).append(';');
      if (now.toString().equals(last)) return;
      last = now.toString();
    }
    throw new AssertionError("The layout never settled.");
  }

  private AbstractButton button(String actionId) throws Exception {
    return ui(() -> {
      var found = new ArrayList<Component>();
      all(
          proposals(view.proposals()).pane().component(),
          c ->
              c instanceof AbstractButton b
                  && actionId.equals(b.getClientProperty("studio.actionId")),
          found);
      assertFalse(found.isEmpty(), actionId);
      return (AbstractButton) found.getFirst();
    });
  }

  /// The agent changes the area on disk, and the engine now says it moved.
  private ProposalController.AgentTurn agentMovesTheArea() throws Exception {
    var turn = ui(() -> view.proposals().prepareAgentTurn()).get(20, TimeUnit.SECONDS);
    write("gate.ae", MOVED);
    area.set(span(97, 107));
    cellsPath.set(AFTER_CELLS);
    ui(() -> proposals(view.proposals()).finishAgentTurn(turn)).get(20, TimeUnit.SECONDS);
    until(() ->
        proposals(view.proposals()).pane().showingAgent()
            && !proposals(view.proposals()).addressChangesForTest().isEmpty());
    return turn;
  }

  @Test
  void aFastAgentWriteComparesAgainstTheSavedSourceThatWasStillChecking() throws Exception {
    checking.set(true);
    var preparation = ui(() -> view.proposals().prepareAgentTurn());
    until(() -> proposals(view.proposals()).proposal().checkpoint().isPresent());
    assertFalse(preparation.isDone(), "the saved version is not yet bound");
    SwingUtilities.invokeAndWait(() -> {
      checking.set(false);
      view.proposals().languageChanged();
    });
    var turn = preparation.get(10, TimeUnit.SECONDS);
    write("gate.ae", MOVED);
    area.set(span(97, 107));
    checking.set(true);
    ui(() -> proposals(view.proposals()).finishAgentTurn(turn)).get(10, TimeUnit.SECONDS);
    assertTrue(ui(() -> proposals(view.proposals()).addressChangesForTest().isEmpty()));
    SwingUtilities.invokeAndWait(() -> {
      checking.set(false);
      view.proposals().languageChanged();
    });
    until(() -> !proposals(view.proposals()).addressChangesForTest().isEmpty());
    assertEquals(
        MOVE, ui(() -> proposals(view.proposals()).addressChangesForTest().getFirst().sentence()));
  }

  @Test
  void aLongCheckLetsTheAgentStartAndReviewExplainsItsTextOnlyComparison() throws Exception {
    checking.set(true);
    var turn = ui(() -> view.proposals().prepareAgentTurn()).get(10, TimeUnit.SECONDS);
    write("gate.ae", MOVED);
    ui(() -> proposals(view.proposals()).finishAgentTurn(turn)).get(10, TimeUnit.SECONDS);
    until(() ->
        showsText(
            proposals(view.proposals()).pane().component(),
            "Studio couldn’t read the design before the agent’s change, so this shows the text difference."));
    assertTrue(ui(() -> proposals(view.proposals()).addressChangesForTest().isEmpty()));
    assertEquals(MOVED, ui(() -> proposals(view.proposals()).review().files().getFirst().after()));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void typingDuringTheTurnKeepsBothVersionsAndOpensTheBuildersEditsFromReview(Theme theme)
      throws Exception {
    SwingUtilities.invokeAndWait(view::dispose);
    openWindow(theme);
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of("gate.ae")));
    until(() -> view.editorPanel().selectPath(Path.of("gate.ae")) && !view.editorPanel().isBusy());
    var turn = ui(() -> view.proposals().prepareAgentTurn()).get(10, TimeUnit.SECONDS);
    String ownEdits = "# My unsaved work\n" + GATE;
    SwingUtilities.invokeAndWait(
        () -> view.editorPanel().selectedEditor().area().setText(ownEdits));
    write("gate.ae", MOVED);
    area.set(span(97, 107));
    ui(() -> proposals(view.proposals()).finishAgentTurn(turn)).get(10, TimeUnit.SECONDS);
    until(() -> proposals(view.proposals()).pane().showingAgent());
    var note =
        (JTextComponent)
            ui(() ->
                ExtensionUiFixture.named(
                    proposals(view.proposals()).pane().component(), "agentEditConflict"));
    assertTrue(
        ui(() ->
            note.isVisible()
                && note.getText().startsWith("You changed gate.ae while the agent was working.")));
    until(() -> !proposals(view.proposals()).addressChangesForTest().isEmpty());
    assertEquals(
        MOVE, ui(() -> proposals(view.proposals()).addressChangesForTest().getFirst().sentence()));
    assertTrue(ui(() -> view.view3dPane().comparisonShowing()));
    for (String action :
        List.of(
            "proposal.accept-file", "proposal.reject-file", "proposal.accept", "proposal.reject")) {
      var decision = button(action);
      assertTrue(ui(decision::isVisible), action);
      // Each one changes files, so a blocked one must do nothing however it is pressed.
      SwingUtilities.invokeAndWait(() -> BlockedButtons.assertInert(decision, shortcuts(action)));
      var reason = ui(() -> view.unavailableReason(action));
      assertNotNull(reason, action);
      var description = action.endsWith("-file") ? reason + "\ngate.ae" : reason;
      assertEquals(
          description, ui(() -> decision.getAccessibleContext().getAccessibleDescription()));
    }
    until(() -> !proposals(view.proposals()).busy());
    assertTrue(ui(() -> proposals(view.proposals()).proposal().decidedFiles().isEmpty()));
    assertEquals(MOVED, read("gate.ae"));
    assertEquals(MOVED, ui(() -> proposals(view.proposals()).review().files().getFirst().after()));
    assertEquals(ownEdits, ui(() -> view.editorPanel().currentText()));
    var open = button("proposal.open-conflicting-file");
    assertTrue(ui(() -> open.isVisible() && Buttons.acts(open) && open.isFocusable()));
    ReviewScreenshotTest.shoot(
        "agent-edit-conflict", theme, view, new java.awt.Dimension(1440, 900));
    assertTrue(
        ui(() ->
            DockAreaTest.boundsIn(note, view).getMaxY()
                <= DockAreaTest.boundsIn(
                        ExtensionUiFixture.named(view, "agentAddressSection"), view)
                    .getMinY()),
        "the conflict leads the address rows");
    SwingUtilities.invokeAndWait(open::doClick);
    assertEquals(ownEdits, ui(() -> view.editorPanel().currentText()));
    assertEquals(MOVED, read("gate.ae"));
  }

  /// If the current cells cannot be read, After reports the failure and Retry refreshes Review.
  /// Before keeps the checkpoint's cells throughout.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void cellsThatCouldNotBeReadAreSaidAndRetryReadsThem(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(view::dispose);
    openWindow(theme);
    var failing = new AtomicBoolean();
    SwingUtilities.invokeAndWait(() ->
        proposals(view.proposals())
            .cellsForTest(() -> {
              if (failing.get()) throw new IOException("No answer.");
              return cellsPath.get();
            }));
    var turn = ui(() -> view.proposals().prepareAgentTurn()).get(20, TimeUnit.SECONDS);
    failing.set(true);
    write("gate.ae", MOVED);
    area.set(span(97, 107));
    cellsPath.set(AFTER_CELLS);
    ui(() -> proposals(view.proposals()).finishAgentTurn(turn)).get(20, TimeUnit.SECONDS);
    until(() ->
        ExtensionUiFixture.named(view, "reviewCellsRetry") instanceof AbstractButton retry
            && retry.isVisible());
    assertTrue(
        ui(() ->
            showsText(view, "Studio couldn’t read the cells for this comparison. No answer.")));
    ReviewScreenshotTest.shoot(
        "review-cells-unread", theme, view, new java.awt.Dimension(1440, 900));

    failing.set(false);
    var retry = (AbstractButton) ui(() -> ExtensionUiFixture.named(view, "reviewCellsRetry"));
    SwingUtilities.invokeAndWait(retry::doClick);
    until(() -> !retry.isVisible());
    assertFalse(
        ui(() ->
            showsText(view, "Studio couldn’t read the cells for this comparison. No answer.")));
  }

  /// Why the cells could not be read is said in both views, Before as the checkpoint was saved and
  /// After as today, with the engine's exact refusal under Details, and Retry stays on After.
  @Test
  void whyTheCellsCouldNotBeReadIsSaidInBothViewsWithDetails() throws Exception {
    var refusal =
        org.assemblyengine.studio.serve.ServeError.of(
            -32602,
            "Invalid params",
            java.util.Map.of("finding", java.util.Map.of("cause", "no_design", "code", "AE7006")));
    String reason = "No block list is chosen for design checks.";
    SwingUtilities.invokeAndWait(() ->
        proposals(view.proposals())
            .cellsForTest(() -> {
              throw new IOException(reason, refusal);
            }));
    var turn = ui(() -> view.proposals().prepareAgentTurn()).get(20, TimeUnit.SECONDS);
    write("gate.ae", MOVED);
    area.set(span(97, 107));
    ui(() -> proposals(view.proposals()).finishAgentTurn(turn)).get(20, TimeUnit.SECONDS);
    var pane = view.view3dPane();
    until(() -> pane.reviewSaysForTest(false).endsWith(reason));
    assertEquals(
        "Studio couldn’t read the cells when this checkpoint was saved. " + reason,
        ui(() -> pane.reviewSaysForTest(true)));
    assertEquals(
        "Studio couldn’t read the cells for this comparison. " + reason,
        ui(() -> pane.reviewSaysForTest(false)));
    for (boolean was : List.of(true, false)) {
      var details = ui(() -> pane.reviewDetailsForTest(was));
      assertTrue(
          details.startsWith("ae/scene/designCells: Invalid params (code -32602)\n")
              && details.contains("\"cause\":\"no_design\"")
              && details.contains("\"code\":\"AE7006\""),
          details);
    }
    for (String name : List.of("reviewBeforeCellsDetails", "reviewAfterCellsDetails"))
      assertEquals(
          "Details",
          ui(() -> ((AbstractButton) ExtensionUiFixture.named(pane, name)).getText()),
          name);
    assertTrue(ui(() -> ExtensionUiFixture.named(pane, "reviewCellsRetry").isVisible()));
  }

  @Test
  void anAgentsChangesAreOneScreenListedByAddressWithKeepAndUndo() throws Exception {
    agentMovesTheArea();

    assertTrue(
        ui(() ->
            showsText(proposals(view.proposals()).pane().component(), "Changes from the agent")));
    assertEquals("Keep changes", button("proposal.accept").getText());
    assertEquals("Undo changes…", button("proposal.reject").getText());
    assertTrue(
        ui(() -> showsText(proposals(view.proposals()).pane().component(), "1 file to decide")));
    assertFileChoices(true);
    assertFileHelp("Keep leaves the saved file in place. Undo restores the checkpoint copy.");
    assertFalse(
        ui(() -> showsText(proposals(view.proposals()).pane().component(), "Accept all 1 file")));
    var listed = ui(() -> proposals(view.proposals()).pane().addresses().changes());
    assertEquals(List.of(MOVE), listed.stream().map(c -> c.sentence()).toList());
    assertEquals(new DesignAddress("gate", AREA), listed.getFirst().designAddress());
    assertTrue(statusText().contains("Agent changes · 1 file to decide"), statusText());
  }

  @Test
  void nestedFileDecisionButtonsCanBeScrolledIntoViewInTheMountedReview() throws Exception {
    var folder = "designs/east-approach/service-platform/retaining-walls/";
    var path = folder + "north-platform-retaining-wall.ae";
    var shortPath = folder + "south.ae";
    var controller = proposals(view.proposals());
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    var turn = ui(controller::prepareAgentTurn).get(20, TimeUnit.SECONDS);
    var nestedFiles =
        List.of(
            path,
            shortPath,
            folder + "access-landing.ae",
            folder + "drainage.ae",
            folder + "east-corner.ae",
            folder + "west-footing.ae",
            folder + "inspection-stair.ae",
            folder + "service-ramp.ae",
            folder + "stair-landing.ae");
    for (var file : nestedFiles) write(file, "# New approach work\n");
    ui(() -> controller.finishAgentTurn(turn)).get(20, TimeUnit.SECONDS);
    until(() -> controller.pane().showingAgent() && !controller.busy());
    assertEquals(nestedFiles.size(), ui(() -> controller.pane().files().pending().size()));
    selectReviewFile(path);
    assertSelectedFile(path + ", Added");

    var keep = button("proposal.accept-file");
    var undo = button("proposal.reject-file");
    var undoAll = button("proposal.reject");
    SwingUtilities.invokeAndWait(() -> {
      view.setSize(UIScale.scale(1440), UIScale.scale(900));
      settle(view);
      view.run("proposal.review-files");
      var dock = view.dockHost();
      var sizes = dock.sizes();
      for (int width : List.of(344, 220)) {
        dock.sizes(new PaneLayout.Sizes(width, sizes.right(), sizes.editor(), sizes.bottom()));
        settle(view);
        assertEquals("review", dock.selectedTaskPane());
        assertEquals(
            width, controller.pane().component().getWidth(), "the review fits its allotted width");
        assertFileButtonsCanScrollIntoView(keep, undo);
        assertButtonFullyVisible(undoAll);
      }
    });
    for (var file : List.of(path, shortPath)) {
      selectReviewFile(file);
      SwingUtilities.invokeAndWait(() -> {
        settle(view);
        assertNestedFileTarget(controller.pane(), keep, undo, file, file.equals(shortPath));
      });
    }
    selectReviewFile(path);
    if (UIScale.getUserScaleFactor() == 1f)
      ReviewScreenshotTest.shootEveryTheme(
          "review-agent-nested-file", view, new Dimension(1440, 900));
    SwingUtilities.invokeAndWait(() -> checkMinimumWidthReview(keep, undo));
  }

  private static void assertNestedFileTarget(
      ReviewTestHooks.Pane pane,
      AbstractButton keep,
      AbstractButton undo,
      String path,
      boolean nameFits) {
    var list = (JList<?>) ExtensionUiFixture.named(pane.component(), "proposalFiles");
    assertSelectedPathInRow(list, path, nameFits);
    assertTrue(showsText(pane.files().diff(), path), path);
    assertFileButtonTarget(keep, "Keep file", path);
    assertFileButtonTarget(undo, "Undo file…", path);
  }

  private void checkMinimumWidthReview(AbstractButton keep, AbstractButton undo) {
    view.setSize(960, 640);
    settle(view);
    view.run("proposal.review-files");
    settle(view);
    assertEquals("review", view.dockHost().selectedTaskPane());
    var viewport =
        assertInstanceOf(JViewport.class, SwingUtilities.getAncestorOfClass(JViewport.class, keep));
    viewport.setViewPosition(new java.awt.Point());
    assertFileButtonsCanScrollIntoView(keep, undo);
    assertTrue(viewport.getViewPosition().y > 0, "the file controls are below the first page");
  }

  private static <T> void assertSelectedPathInRow(JList<T> list, String path, boolean nameFits) {
    int selected = list.getSelectedIndex();
    var bounds = list.getCellBounds(selected, selected);
    var hover = new MouseEvent(list, MouseEvent.MOUSE_MOVED, 0, 0, 1, bounds.y + 1, 0, false);
    assertEquals(path, list.getToolTipText(hover));
    var row =
        assertInstanceOf(
            Container.class,
            list.getCellRenderer()
                .getListCellRendererComponent(
                    list, list.getSelectedValue(), selected, true, false));
    var name = assertInstanceOf(JLabel.class, row.getComponent(0));
    var badge = assertInstanceOf(JLabel.class, row.getComponent(1));
    assertEquals("Added", badge.getText());
    assertTrue(name.getX() + name.getWidth() <= badge.getX(), "the badge overlaps the file name");
    assertTrue(badge.getX() + badge.getWidth() <= row.getWidth(), "the badge is clipped");
    assertTrue(name.getText().endsWith(Path.of(path).getFileName().toString()), name.getText());
    if (nameFits)
      assertTrue(
          name.getPreferredSize().width <= name.getWidth(),
          () -> name.getText() + " is clipped to " + name.getWidth() + " px");
  }

  private static void assertFileButtonTarget(AbstractButton button, String label, String path) {
    assertEquals(label, button.getText());
    var access = button.getAccessibleContext();
    assertEquals(label.replace("…", "") + " for " + path, access.getAccessibleName());
    assertEquals(path, access.getAccessibleDescription());
  }

  private static void assertFileButtonsCanScrollIntoView(AbstractButton keep, AbstractButton undo) {
    keep.scrollRectToVisible(new Rectangle(keep.getSize()));
    undo.scrollRectToVisible(new Rectangle(undo.getSize()));
    assertButtonFullyVisible(keep);
    assertButtonFullyVisible(undo);
  }

  private static void assertButtonFullyVisible(AbstractButton button) {
    assertTrue(button.isVisible() && Buttons.acts(button), button.getName());
    var bounds = new Rectangle(button.getSize());
    assertTrue(bounds.width > 0 && bounds.height > 0, button.getName());
    assertEquals(bounds, button.getVisibleRect(), button.getName());
  }

  @Test
  void wrappedAddressRowsNeverOverlapWhateverThePaneWidth() throws Exception {
    agentMovesTheArea();
    // Wide to narrow and back, as a resized pane goes: a row is laid out at the width before.
    for (int width : List.of(460, 300, 340, 420, 300)) {
      var overlaps =
          ui(() -> {
            var pane = proposals(view.proposals()).pane();
            pane.component().setSize(width, 640);
            settle(pane.component());
            var list = pane.addresses();
            var row = list.row(list.changes().getFirst());
            assertNotNull(row);
            // The row holds its whole sentence and the element under it.
            var inside = new ArrayList<Component>();
            all(
                row,
                c -> c.isVisible() && (c instanceof JLabel || c instanceof JTextComponent),
                inside);
            for (var part : inside)
              assertTrue(
                  part.getY() + part.getHeight() <= row.getHeight(),
                  "a part of the row is cut off at " + width + ": " + part.getBounds());
            // And nothing in the pane draws over any other text.
            var texts = new ArrayList<Component>();
            all(
                pane.component(),
                c ->
                    isVisibleTo(pane.component(), c)
                        && ((c instanceof JLabel l && l.getText() != null && !l.getText().isBlank())
                            || (c instanceof JTextComponent t && !t.getText().isBlank())),
                texts);
            var found = new StringBuilder();
            for (int i = 0; i < texts.size(); i++)
              for (int j = i + 1; j < texts.size(); j++) {
                var a = bounds(texts.get(i), pane.component());
                var b = bounds(texts.get(j), pane.component());
                if (a.intersects(b))
                  found
                      .append(describe(texts.get(i)))
                      .append(" over ")
                      .append(describe(texts.get(j)))
                      .append("; ");
              }
            return found.toString();
          });
      assertEquals("", overlaps, "text overlaps at " + width);
    }
  }

  private static java.awt.Rectangle bounds(Component part, Component in) {
    return SwingUtilities.convertRectangle(part.getParent(), part.getBounds(), in);
  }

  private static boolean isVisibleTo(Component root, Component c) {
    for (var up = c; up != null && up != root; up = up.getParent())
      if (!up.isVisible()) return false;
    return c.getWidth() > 0 && c.getHeight() > 0;
  }

  private static String describe(Component c) {
    return c instanceof JTextComponent t
        ? "'" + t.getText() + "'"
        : "'" + ((JLabel) c).getText() + "'";
  }

  @Test
  void aChangesOwnCommandsActOnTheFileThatHoldsItAndKeepTheReviewForTheConversation()
      throws Exception {
    agentMovesTheArea();
    SwingUtilities.invokeAndWait(() -> {
      var list = proposals(view.proposals()).pane().addresses();
      list.selectQuietly(list.changes().getFirst());
    });
    assertNull(ui(() -> view.unavailableReason("review.reveal-change")));
    run("review.reveal-change");
    assertTrue(ui(() -> view.view3dPane().comparisonShowing()));
    assertTrue(ui(() -> view.proposals().isOpen()), "showing a change decides nothing");

    assertNull(ui(() -> view.unavailableReason("review.return-to-chat")));
    run("review.return-to-chat");
    assertTrue(ui(() -> view.proposals().isOpen()), "the comparison stays pending");

    // The native host verifies an agent's work a file at a time, so a change is decided with the
    // file that holds it, under the same conditions as Keep file.
    for (var pair :
        List.of(
            List.of("review.accept-change", "proposal.accept-file"),
            List.of("review.reject-change", "proposal.reject-file")))
      assertEquals(
          ui(() -> view.unavailableReason(pair.get(1))),
          ui(() -> view.unavailableReason(pair.get(0))),
          pair.get(0));
  }

  @Test
  void aFinishedTurnLeavesWorkInPlaceAndTheAgentCanResumeTheSameComparison() throws Exception {
    var turn = ui(() -> view.proposals().prepareAgentTurn()).get(20, TimeUnit.SECONDS);
    write("gate.ae", MOVED);
    area.set(span(97, 107));
    cellsPath.set(AFTER_CELLS);
    ui(() -> proposals(view.proposals()).finishAgentTurn(turn, () -> false))
        .get(20, TimeUnit.SECONDS);

    var editor = view.editorPanel();
    assertFalse(ui(editor::comparing));
    var agent = view.agentPanelForTest();
    var reviewEdits =
        (AbstractButton) ui(() -> ExtensionUiFixture.named(agent, "agentReviewEdits"));
    assertTrue(ui(() -> ExtensionUiFixture.named(agent, "agentPendingReview").isVisible()));
    SwingUtilities.invokeAndWait(reviewEdits::doClick);
    assertTrue(ui(editor::comparing));
    var diff = ui(() -> proposals(view.proposals()).pane().files().diff());

    var pause = (AbstractButton) ui(() -> ExtensionUiFixture.named(editor, "pauseComparison"));
    SwingUtilities.invokeAndWait(pause::doClick);
    assertFalse(ui(editor::comparing));
    assertTrue(ui(() -> view.proposals().isOpen()));
    assertEquals(MOVED, read("gate.ae"));

    run("proposal.review-files");
    assertTrue(ui(editor::comparing));
    assertSame(diff, ui(() -> proposals(view.proposals()).pane().files().diff()));
    run("review.return-to-chat");
    assertFalse(ui(editor::comparing));
    assertTrue(ui(() -> view.proposals().isOpen()));
  }

  @Test
  void aLaterTurnLeavesTheRestoredTabOpenWhileReviewRetainsTheUndoneDeletion() throws Exception {
    var deleted = Path.of("fence.ae");
    var fence = "# Fence design\n";
    write(deleted.toString(), fence);
    var controller = proposals(view.proposals());
    var editor = view.editorPanel();
    SwingUtilities.invokeAndWait(() -> {
      view.stopWatchingSiteForTest();
      editor.open(deleted);
    });
    until(() -> deleted.equals(editor.currentFile()));

    var first = ui(controller::prepareAgentTurn).get(20, TimeUnit.SECONDS);
    Files.delete(site.resolve(deleted));
    write("gate.ae", MOVED);
    ui(() -> controller.finishAgentTurn(first)).get(20, TimeUnit.SECONDS);
    until(() -> !controller.agentOwnsDisk());
    assertFalse(ui(() -> editor.selectPath(deleted)));

    SwingUtilities.invokeAndWait(() -> controller.pane().selectFile(deleted.toString()));
    assertNull(ui(() -> view.unavailableReason("proposal.reject-file")));
    run("proposal.reject-file");
    until(() ->
        !controller.busy()
            && controller.proposal().decidedFiles().get(deleted.toString()) == FileDecision.UNDONE);
    assertEquals(fence, read(deleted.toString()));
    SwingUtilities.invokeAndWait(() -> editor.open(deleted));
    until(() -> deleted.equals(editor.currentFile()));
    var restored = ui(editor::current);
    var adoptionRead = new AtomicBoolean();
    SwingUtilities.invokeAndWait(() ->
        EditorTestHooks.reloadDelivery(
            editor,
            publish -> {
              adoptionRead.set(true);
              SwingUtilities.invokeLater(publish);
            }));

    var second = ui(controller::prepareAgentTurn).get(20, TimeUnit.SECONDS);
    assertEquals(first.checkpoint(), second.checkpoint());
    write("gate.ae", MOVED + "# Another agent edit\n");
    ui(() -> controller.finishAgentTurn(second, () -> false)).get(20, TimeUnit.SECONDS);
    until(() -> !controller.agentOwnsDisk());
    assertTrue(
        ui(() ->
            controller.review().files().stream()
                .anyMatch(file ->
                    file.path().equals(deleted.toString())
                        && file.kind() == FileChange.Kind.DELETED)));
    assertEquals(
        FileDecision.UNDONE,
        ui(() -> controller.proposal().decidedFiles().get(deleted.toString())));
    assertTrue(ui(() -> editor.hasOpenTab(restored)), "the restored editor must survive");
    assertFalse(adoptionRead.get(), "Review's historical row must not schedule an editor read");
    assertEquals(fence, ui(restored.buffer::text));
    assertEquals(fence, read(deleted.toString()));
  }

  @Test
  void selectingAChangeSelectsItsElementAndAddress() throws Exception {
    agentMovesTheArea();
    SwingUtilities.invokeAndWait(this::selectFirstReviewAddress);

    assertEquals("gate", ui(view::selectedElementForTest));
    assertEquals(new DesignAddress("gate", AREA), ui(view::shownAddressForTest));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void keepingFromAnAddressRevealRespectsIndependentShapeNavigation(boolean cycle)
      throws Exception {
    var next = new ShapeId("areas", 1, "box");
    var original = new ShapeId("areas", 2, "box");
    SwingUtilities.invokeAndWait(() -> {
      view.selectElementForTest("gate");
      var shapes = view.shapesForTest();
      shapes.rebuild(threeAreaMembers());
      shapes.select(original, this);
    });
    agentMovesTheArea();
    SwingUtilities.invokeAndWait(() -> {
      var shapes = view.shapesForTest();
      shapes.rebuild(threeAreaMembers());

      selectFirstReviewAddress();
      assertEquals(AREA, view.elementInspector().currentAddress());

      if (cycle) {
        // Move away from the Review address before a member reply can be installed.
        assertNull(view.unavailableReason("scene.next-shape"));
        view.run("scene.next-shape");
        assertEquals(next, view.elementInspector().currentAddress());
      }

      shapes.rebuild(threeAreaMembers());
      assertEquals(cycle ? next : AREA, view.elementInspector().currentAddress());
    });

    run("proposal.accept");
    until(() -> !view.proposals().isOpen() && !proposals(view.proposals()).busy());
    SwingUtilities.invokeAndWait(() -> {
      view.shapesForTest().rebuild(threeAreaMembers());
      assertEquals(cycle ? next : original, view.elementInspector().currentAddress());
    });
  }

  private WorkspaceClient.Members threeAreaMembers() {
    return reply("gate", areas(area.get(), span(120, 130), span(140, 150)));
  }

  @Test
  void reviewAddressWaitsForTheMembersThatContainIt() throws Exception {
    agentMovesTheArea();
    SwingUtilities.invokeAndWait(() -> {
      view.selectElementForTest("gate");
      var shapes = view.shapesForTest();
      shapes.clear();
      selectFirstReviewAddress();

      var setting = new ShapeId("height", -1, null);
      shapes.rebuild(reply("gate", areas(), height(64)));
      shapes.hover(setting, this);
      assertNull(view.elementInspector().currentAddress());
      assertTrue(InspectorTestHooks.selectMessageAddress(view.elementInspector(), setting));

      // The message's setting still exists, so the model alone would leave it selected.
      shapes.rebuild(reply("gate", areas(area.get()), height(64)));
      assertEquals(AREA, view.elementInspector().currentAddress());
    });
  }

  private void selectFirstReviewAddress() {
    var list = proposals(view.proposals()).pane().addresses();
    var row = list.row(list.changes().getFirst());
    row.dispatchEvent(
        new MouseEvent(row, MouseEvent.MOUSE_PRESSED, 0, 0, 3, 3, 1, false, MouseEvent.BUTTON1));
  }

  // Plant: Keep saving only the address changes that had arrived, with nowhere for a later answer
  // to go, reopens the Undo's Review with an empty list for good.
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void addressChangesThatArriveAfterKeepAreListedWhenItIsUndone(boolean afterUndo)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> view.selectElementForTest("gate"));
    SwingUtilities.invokeAndWait(() -> {
      view.shapesForTest().rebuild(reply("gate", areas(area.get())));
      view.shapesForTest().select(AREA, this);
    });
    var turn = ui(() -> view.proposals().prepareAgentTurn()).get(20, TimeUnit.SECONDS);
    var answers = new CompletableFuture<Void>();
    held.set(answers);
    write("gate.ae", MOVED);
    area.set(span(97, 107));
    cellsPath.set(AFTER_CELLS);
    ui(() -> proposals(view.proposals()).finishAgentTurn(turn)).get(20, TimeUnit.SECONDS);
    until(() ->
        proposals(view.proposals()).pane().showingAgent() && !proposals(view.proposals()).busy());
    assertEquals(List.of(), ui(() -> proposals(view.proposals()).addressChangesForTest()));

    // The builder keeps the changes before the engine has said what moved.
    run("proposal.accept");
    until(() -> !view.proposals().isOpen() && !proposals(view.proposals()).busy());
    held.set(null);
    if (!afterUndo) answers.complete(null);

    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of("gate.ae")));
    until(() -> view.editorPanel().selectPath(Path.of("gate.ae")) && !view.editorPanel().isBusy());
    undoKeptChanges();
    until(() -> view.proposals().isOpen() && proposals(view.proposals()).pane().showingAgent());
    if (afterUndo) answers.complete(null);

    until(() ->
        proposals(view.proposals()).addressChangesForTest().stream()
            .map(c -> c.sentence())
            .toList()
            .equals(List.of(MOVE)));
    assertEquals(
        List.of(MOVE),
        ui(() -> proposals(view.proposals()).pane().addresses().changes()).stream()
            .map(c -> c.sentence())
            .toList());
  }

  /// The agent moves the area while the engine's answers about it wait for `answers`.
  private void agentMovesTheAreaWithHeldAnswers(
      CompletableFuture<Void> answers, Span to, String text) throws Exception {
    var turn = ui(() -> view.proposals().prepareAgentTurn()).get(20, TimeUnit.SECONDS);
    held.set(answers);
    write("gate.ae", text);
    area.set(to);
    cellsPath.set(AFTER_CELLS);
    ui(() -> proposals(view.proposals()).finishAgentTurn(turn)).get(20, TimeUnit.SECONDS);
    until(() ->
        proposals(view.proposals()).pane().showingAgent() && !proposals(view.proposals()).busy());
    // The review can show before it asks, and a question asked after this is answered at once.
    until(() -> asked.get() == answers);
    held.set(null);
  }

  private void selectTheArea() throws Exception {
    SwingUtilities.invokeAndWait(() -> view.selectElementForTest("gate"));
    SwingUtilities.invokeAndWait(() -> {
      view.shapesForTest().rebuild(reply("gate", areas(area.get())));
      view.shapesForTest().select(AREA, this);
    });
  }

  /// Delivers the real address answer after the checkpoint advances and before Keep publishes the
  /// review's history. The file worker waits outside the proposal lock during delivery.
  private void keepWhileTheAnswerArrives(CompletableFuture<Void> answers, Runnable meanwhile)
      throws Exception {
    var committed = new CompletableFuture<Void>();
    var publish = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() ->
        proposals(view.proposals())
            .afterKeepCommitForTest(() -> {
              committed.complete(null);
              publish.join();
            }));
    try {
      run("proposal.accept");
      committed.get(20, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(view.proposals().isOpen());
        assertTrue(proposals(view.proposals()).busy());
        meanwhile.run();
        answers.complete(null);
      });
      // Completing the engine answer above posts its address delivery ahead of this EDT check.
      SwingUtilities.invokeAndWait(() -> assertTrue(proposals(view.proposals()).busy()));
    } finally {
      publish.complete(null);
    }
    until(() -> !view.proposals().isOpen() && !proposals(view.proposals()).busy());
  }

  private void undoTheKeep() throws Exception {
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of("gate.ae")));
    until(() -> view.editorPanel().selectPath(Path.of("gate.ae")) && !view.editorPanel().isBusy());
    undoKeptChanges();
    until(() -> view.proposals().isOpen() && proposals(view.proposals()).pane().showingAgent());
  }

  private List<String> listed() throws Exception {
    return ui(() -> proposals(view.proposals()).addressChangesForTest()).stream()
        .map(c -> c.sentence())
        .toList();
  }

  // Keep closes Review before saving its change list. An answer delivered during that interval
  // must still appear when Undo reopens Review. Count answers received during closing to verify
  // the test exercises that ordering.
  @Test
  void anAnswerArrivingWhileKeepClosesReviewIsListedWhenItIsUndone() throws Exception {
    selectTheArea();
    var answers = new CompletableFuture<Void>();
    agentMovesTheAreaWithHeldAnswers(answers, span(97, 107), MOVED);
    keepWhileTheAnswerArrives(answers, () -> {});
    assertEquals(1, ui(() -> proposals(view.proposals()).answersWhileClosingForTest()));
    undoTheKeep();
    until(() -> !proposals(view.proposals()).pane().addresses().changes().isEmpty());
    assertEquals(List.of(MOVE), listed());
  }

  // Plant: keeping an answer that comes while the engine checks the design again, as the open
  // Review never would, lists changes the engine no longer stands behind.
  @Test
  void anAnswerWhileKeepClosesReviewDuringANewCheckIsNotKept() throws Exception {
    selectTheArea();
    var answers = new CompletableFuture<Void>();
    agentMovesTheAreaWithHeldAnswers(answers, span(97, 107), MOVED);
    keepWhileTheAnswerArrives(answers, () -> checking.set(true));
    assertEquals(0, ui(() -> proposals(view.proposals()).answersWhileClosingForTest()));
    checking.set(false);
    undoTheKeep();
    assertEquals(List.of(), listed());
  }

  // Plant: holding one pending Keep at a time lets the next decision replace it, and the first
  // Keep's late answer is dropped.
  @Test
  void aLaterDecisionDoesNotTakeAnEarlierKeepsLateAnswer() throws Exception {
    selectTheArea();
    var first = new CompletableFuture<Void>();
    agentMovesTheAreaWithHeldAnswers(first, span(97, 107), MOVED);
    run("proposal.accept");
    until(() -> !view.proposals().isOpen() && !proposals(view.proposals()).busy());
    var kept = ui(() -> proposals(view.proposals()).lastAcceptanceForTest());
    assertEquals(List.of(), ui(() -> proposals(view.proposals()).acceptedChangesForTest(kept)));

    // A second agent turn is kept, with its own answer at once, before the first answer lands.
    agentMovesTheAreaWithHeldAnswers(
        CompletableFuture.completedFuture(null), span(98, 108), "# Again\n" + MOVED);
    until(() -> !proposals(view.proposals()).addressChangesForTest().isEmpty());
    run("proposal.accept");
    until(() -> !view.proposals().isOpen() && !proposals(view.proposals()).busy());
    assertTrue(ui(() -> proposals(view.proposals()).lastAcceptanceForTest()) != kept);

    first.complete(null);
    until(() ->
        proposals(view.proposals()).acceptedChangesForTest(kept) != null
            && !proposals(view.proposals()).acceptedChangesForTest(kept).isEmpty());
    assertEquals(
        List.of(MOVE),
        ui(() -> proposals(view.proposals()).acceptedChangesForTest(kept)).stream()
            .map(c -> c.sentence())
            .toList());
  }

  // Plant: a late answer for a Keep whose reopened Review was then undone writes a list for a
  // decision no Undo can reach.
  @Test
  void aLateAnswerForAKeepThatWasUndoneAndDroppedKeepsNothing() throws Exception {
    selectTheArea();
    var answers = new CompletableFuture<Void>();
    agentMovesTheAreaWithHeldAnswers(answers, span(97, 107), MOVED);
    run("proposal.accept");
    until(() -> !view.proposals().isOpen() && !proposals(view.proposals()).busy());
    var kept = ui(() -> proposals(view.proposals()).lastAcceptanceForTest());
    undoTheKeep();

    // Undo changes lets the reopened Keep go, so it leaves the history.
    run("proposal.reject");
    until(() -> !view.proposals().isOpen() && !proposals(view.proposals()).busy());
    assertEquals(null, ui(() -> proposals(view.proposals()).acceptedChangesForTest(kept)));

    answers.complete(null);
    SwingUtilities.invokeAndWait(() -> {});
    SwingUtilities.invokeAndWait(() -> {});
    assertEquals(null, ui(() -> proposals(view.proposals()).acceptedChangesForTest(kept)));
  }

  // Plant: an address answer that lands after the workspace closed lists changes in a pane that
  // belongs to no open review.
  @Test
  void anAddressAnswerArrivingAfterCloseListsNothing() throws Exception {
    selectTheArea();
    var answers = new CompletableFuture<Void>();
    agentMovesTheAreaWithHeldAnswers(answers, span(97, 107), MOVED);
    assertEquals(List.of(), listed());

    SwingUtilities.invokeAndWait(() -> view.proposals().close());
    // Completing the engine answer posts its delivery ahead of the EDT checks below.
    answers.complete(null);
    SwingUtilities.invokeAndWait(() -> {});
    SwingUtilities.invokeAndWait(() -> {});
    assertEquals(List.of(), listed());
    assertEquals(List.of(), ui(() -> proposals(view.proposals()).pane().addresses().changes()));
  }

  @Test
  void keepingLeavesTheElementAndAddressAndAnUndoOfTheKeepReopensTheSameScreen() throws Exception {
    SwingUtilities.invokeAndWait(() -> view.selectElementForTest("gate"));
    SwingUtilities.invokeAndWait(() -> {
      view.shapesForTest().rebuild(reply("gate", areas(area.get())));
      view.shapesForTest().select(AREA, this);
    });
    assertEquals(Optional.of(AREA), ui(() -> view.shapesForTest().current()));
    agentMovesTheArea();

    run("proposal.accept");
    until(() -> !view.proposals().isOpen() && !proposals(view.proposals()).busy());

    assertTrue(statusText().contains("Changes kept."), statusText());
    // Keep the decision in the conversation after the status message expires.
    assertTrue(ui(() -> showsText(view.agentPanelForTest(), "Changes kept.")));
    assertEquals("gate", ui(view::selectedElementForTest));
    assertEquals(new DesignAddress("gate", AREA), ui(view::shownAddressForTest));
    // The members reload that follows a decision forgets the current shape, and it comes back.
    SwingUtilities.invokeAndWait(() -> {
      view.shapesForTest().clear();
      view.shapesForTest().rebuild(reply("gate", areas(area.get())));
    });
    assertEquals(Optional.of(AREA), ui(() -> view.shapesForTest().current()));
    assertEquals("Undo Keep agent changes", ui(view.proposals()::acceptUndoName));

    // The builder's source opens now, and Command Z in it undoes the keep.
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of("gate.ae")));
    until(() -> view.editorPanel().selectPath(Path.of("gate.ae")) && !view.editorPanel().isBusy());
    undoKeptChanges();
    until(() -> view.proposals().isOpen() && proposals(view.proposals()).review() != null);
    until(() -> proposals(view.proposals()).pane().showingAgent());

    // The same comparison and addresses return, with one decision for the saved changes.
    assertTrue(
        ui(() ->
            showsText(proposals(view.proposals()).pane().component(), "Changes from the agent")));
    assertEquals("Keep changes", button("proposal.accept").getText());
    assertEquals("Undo changes", button("proposal.reject").getText());
    assertEquals(
        List.of(MOVE),
        ui(() -> proposals(view.proposals()).pane().addresses().changes()).stream()
            .map(c -> c.sentence())
            .toList());
    assertFileChoices(false);
    assertEquals(MOVED.replace("# The agent moved the area\n", ""), read("gate.ae"));

    run("proposal.accept");
    until(() -> !view.proposals().isOpen() && !proposals(view.proposals()).busy());
    assertEquals(MOVED, read("gate.ae"));
    assertTrue(statusText().contains("Changes kept."), statusText());
  }

  @Test
  void reopenedReviewOffersOneDecisionForTheKeptPartOfTheTurn() throws Exception {
    var controller = proposals(view.proposals());
    var pane = controller.pane();
    write("fence.ae", "# Fence\n");
    write("rail.ae", "# Rail\n");
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    var turn = ui(controller::prepareAgentTurn).get(20, TimeUnit.SECONDS);
    Files.delete(site.resolve("fence.ae"));
    Files.delete(site.resolve("rail.ae"));
    write("gate.ae", MOVED);
    write("signal.ae", "# New signal\n");
    ui(() -> controller.finishAgentTurn(turn)).get(20, TimeUnit.SECONDS);
    until(() -> pane.showingAgent() && !controller.busy());

    decidePartOfTurn(pane);
    ReviewScreenshotTest.shootEveryTheme(
        "review-agent-partly-decided", pane.component(), new Dimension(460, 700));
    selectReviewFile("signal.ae");
    assertFileChoices(true);
    assertFileHelp("Keep leaves the new file in place. Undo removes it.");
    run("proposal.accept");
    until(() -> !controller.isOpen() && !controller.busy());

    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of("gate.ae")));
    until(() -> view.editorPanel().selectPath(Path.of("gate.ae")) && !view.editorPanel().isBusy());
    undoKeptChanges();
    until(() -> pane.showingAgent() && controller.proposal().reopened());
    assertReopenedDecision(pane);
    ReviewScreenshotTest.shootEveryTheme(
        "review-agent-reopened-part", pane.component(), new Dimension(460, 700));

    dropReviewWithNewTyping();
  }

  private void decidePartOfTurn(ReviewTestHooks.Pane pane) throws Exception {
    selectReviewFile("gate.ae");
    var diff = ui(pane.files()::diff);
    run("proposal.accept-file");
    until(() -> pane.files().pending().size() == 3);
    assertSelectedFile("gate.ae, Kept");
    assertSame(diff, ui(pane.files()::diff));
    assertFileChoices(false);
    assertFileHelp(
        "Undo keep clears your decision. You’ll need to review this file again."
            + " The saved file stays unchanged.");

    selectReviewFile("fence.ae");
    assertFileHelp("Keep leaves the file deleted. Undo brings back the checkpoint copy.");
    run("proposal.reject-file");
    until(() -> pane.files().pending().size() == 2);
    assertSelectedFile("fence.ae, Undone");
    assertFileChoices(false);
    assertFileHelp("You undid this change. The comparison shows the agent’s saved change.");
    assertTrue(
        ui(() ->
            showsText(
                pane.files().diff(),
                "Checkpoint "
                    + pane.review().checkpoint()
                    + " compared with the saved change you undid")));
    assertTrue(ui(() -> showsText(pane.component(), "2 files to decide")));
    assertTrue(
        ui(() ->
            showsText(
                pane.component(),
                "Keep changes and Undo changes apply only to files still to decide.")));
  }

  @Test
  void undoingKeepLeavesNewAndDeletedFilesAsTheAgentSavedThem() throws Exception {
    var controller = proposals(view.proposals());
    write("fence.ae", "# Fence\n");
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    var turn = ui(controller::prepareAgentTurn).get(20, TimeUnit.SECONDS);
    Files.delete(site.resolve("fence.ae"));
    write("gate.ae", MOVED);
    write("signal.ae", "# New signal\n");
    ui(() -> controller.finishAgentTurn(turn)).get(20, TimeUnit.SECONDS);
    until(() -> controller.pane().showingAgent() && !controller.busy());

    assertKeepRoundTrip(
        "signal.ae",
        "The new file stays on disk.",
        "Undo file removes the new file.",
        Optional.of("# New signal\n"));
    assertKeepRoundTrip(
        "fence.ae",
        "The file stays deleted.",
        "Undo file restores the checkpoint copy.",
        Optional.empty());
  }

  private void assertKeepRoundTrip(
      String path, String diskHelp, String undoHelp, Optional<String> saved) throws Exception {
    var controller = proposals(view.proposals());
    selectReviewFile(path);
    var diff = ui(controller.pane().files()::diff);
    SwingUtilities.invokeAndWait(button("proposal.accept-file")::doClick);
    awaitFileDecision(path, FileDecision.KEPT);
    assertFileHelp(
        "Undo keep clears your decision. You’ll need to review this file again. " + diskHelp);
    var undoKeep = button(ProposalController.UNDO_KEEP);
    SwingUtilities.invokeAndWait(() -> {
      assertFileButtonTarget(undoKeep, "Undo keep", path);
      assertTrue(undoKeep.isVisible() && Buttons.acts(undoKeep));
      undoKeep.doClick();
    });
    awaitFileDecision(path, null);
    assertSame(diff, ui(controller.pane().files()::diff));
    assertFileHelp("This file needs review again. " + diskHelp + " " + undoHelp);
    assertFileOnDisk(path, saved);

    selectReviewFile("gate.ae");
    assertFileHelp("Keep leaves the saved file in place. Undo restores the checkpoint copy.");
    selectReviewFile(path);
    redoKeepWithRefreshHeld(path, saved.isPresent() ? "Added" : "Removed");
    awaitFileDecision(path, FileDecision.KEPT);
    assertSelectedFile(path + ", Kept");
    assertFileHelp(
        "Undo keep clears your decision. You’ll need to review this file again. " + diskHelp);
    assertFileOnDisk(path, saved);
  }

  private void redoKeepWithRefreshHeld(String path, String pendingStanding) throws Exception {
    var controller = proposals(view.proposals());
    var redoKeep = button(ProposalController.REDO_KEEP);
    var release = new CompletableFuture<Void>();
    try {
      SwingUtilities.invokeAndWait(() -> {
        assertFileButtonTarget(redoKeep, "Redo keep", path);
        assertTrue(redoKeep.isVisible() && Buttons.acts(redoKeep));
        redoKeep.doClick();
        // Preparation is queued. The editor commits separately, so this holds the next read.
        controller.holdWorkerForTest(release);
      });
      until(() -> !controller.busy() && controller.proposal().decidedFiles().containsKey(path));
      assertSelectedFile(path + ", " + pendingStanding);
      assertFalse(ui(() -> Buttons.acts(redoKeep)));
      assertEquals(
          ReviewTestHooks.REFRESHING_COMPARISON,
          ui(() -> view.unavailableReason(ProposalController.UNDO_KEEP)));
    } finally {
      release.complete(null);
    }
  }

  private void awaitFileDecision(String path, FileDecision decision) throws Exception {
    var controller = proposals(view.proposals());
    var files = controller.pane().files();
    // The ledger can advance before the comparison and its selected row are published on the EDT.
    until(() -> {
      boolean pending = files.pending().stream().anyMatch(file -> file.path().equals(path));
      return !controller.busy() && pending == (decision == null);
    });
    assertEquals(decision, ui(() -> controller.proposal().decidedFiles().get(path)));
  }

  private void assertFileOnDisk(String path, Optional<String> saved) throws IOException {
    if (saved.isPresent()) assertEquals(saved.get(), read(path));
    else assertTrue(Files.notExists(site.resolve(path)), path);
  }

  private void assertReopenedDecision(ReviewTestHooks.Pane pane) throws Exception {
    assertEquals(
        List.of("gate.ae", "rail.ae", "signal.ae"),
        ui(() -> pane.review().files().stream().map(file -> file.path()).toList()));
    selectReviewFile("signal.ae");
    assertSelectedFile("signal.ae, Added");
    assertFileChoices(false);
    assertFileHelp("Select a file to inspect its saved change.");
    selectReviewFile("rail.ae");
    assertSelectedFile("rail.ae, Removed");
    assertFileChoices(false);
    assertTrue(
        ui(() ->
            showsText(
                pane.files().diff(),
                "Checkpoint "
                    + pane.review().checkpoint()
                    + " compared with the saved change you previously kept")));
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(ExtensionUiFixture.named(pane.component(), "agentRemaining").isVisible());
      var commentHost =
          (Container) ExtensionUiFixture.named(pane.component(), "agentReviewComments");
      assertFalse(
          commentHost.isVisible(), "Send back and its draft are out of the reopened review");
      assertEquals(0, commentHost.getAccessibleContext().getAccessibleChildrenCount());
      var summary = (JTextComponent) ExtensionUiFixture.named(pane.component(), "agentApplied");
      assertTrue(
          summary.getText().contains("This review shows the saved changes you previously kept."));
      var decision =
          (JTextComponent) ExtensionUiFixture.named(pane.component(), "agentDecisionHelp");
      assertTrue(decision.isVisible());
      assertTrue(decision.getText().contains("all the saved changes in this review"));
      assertTrue(decision.getText().contains("unsaved edits undone at the same time"));
      assertTrue(decision.getText().contains("leaves your files and open edits as they are"));
    });
    var keep = button("proposal.accept");
    var undo = button("proposal.reject");
    assertTrue(ui(() -> keep.isVisible() && Buttons.acts(keep) && keep.isFocusable()));
    assertTrue(ui(() -> undo.isVisible() && Buttons.acts(undo) && undo.isFocusable()));
    assertEquals("Undo changes", ui(() -> undo.getAccessibleContext().getAccessibleName()));
  }

  private void dropReviewWithNewTyping() throws Exception {
    var editor = view.editorPanel();
    SwingUtilities.invokeAndWait(() -> editor.selectedEditor().area().append("# My new edit\n"));
    selectReviewFile("gate.ae");
    var keep = button("proposal.accept");
    var reason = ui(() -> view.unavailableReason("proposal.accept"));
    assertNotNull(reason);
    SwingUtilities.invokeAndWait(
        () -> BlockedButtons.assertInert(keep, shortcuts("proposal.accept")));
    assertEquals(reason, ui(() -> keep.getAccessibleContext().getAccessibleDescription()));
    run("proposal.reject");
    until(() -> !view.proposals().isOpen() && !proposals(view.proposals()).busy());
    assertEquals(GATE + "# My new edit\n", ui(editor::currentText));
    assertEquals(GATE, read("gate.ae"));
    assertEquals("# Fence\n", read("fence.ae"));
    assertEquals("# Rail\n", read("rail.ae"));
    assertFalse(Files.exists(site.resolve("signal.ae")));
  }

  private void assertSelectedFile(String spoken) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var list =
          (JList<?>)
              ExtensionUiFixture.named(
                  proposals(view.proposals()).pane().component(), "proposalFiles");
      var selection = list.getAccessibleContext().getAccessibleSelection();
      assertEquals(
          spoken, selection.getAccessibleSelection(0).getAccessibleContext().getAccessibleName());
    });
  }

  private static KeyStroke[] shortcuts(String action) {
    var key = Actions.get(action).keyStroke();
    return key == null ? new KeyStroke[0] : new KeyStroke[] {key};
  }

  private void selectReviewFile(String path) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var files =
          (JList<?>)
              ExtensionUiFixture.named(
                  proposals(view.proposals()).pane().component(), "proposalFiles");
      for (int i = 0; i < files.getModel().getSize(); i++) {
        if (((FileDiff) files.getModel().getElementAt(i)).path().equals(path)) {
          files.setSelectedIndex(i);
          return;
        }
      }
      throw new AssertionError("Missing review file " + path);
    });
  }

  private void assertFileChoices(boolean visible) throws Exception {
    for (var action : List.of("proposal.accept-file", "proposal.reject-file")) {
      var control = button(action);
      assertEquals(visible, ui(() -> control.getParent().isVisible()), action);
      if (visible) assertTrue(ui(() -> Buttons.acts(control) && control.isFocusable()), action);
      else
        assertEquals(
            0, ui(() -> control.getParent().getAccessibleContext().getAccessibleChildrenCount()));
    }
  }

  private void assertFileHelp(String expected) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var help =
          (JTextComponent)
              ExtensionUiFixture.named(
                  proposals(view.proposals()).pane().component(), "agentFileHelp");
      assertTrue(help.isVisible());
      assertEquals(expected, help.getText());
    });
  }

  @Test
  void undoingReportsTheSameOutcomeInTheStatusBarAndAgentPane() throws Exception {
    agentMovesTheArea();

    run("proposal.reject");
    until(() -> !view.proposals().isOpen() && !proposals(view.proposals()).busy());
    assertEquals(GATE, read("gate.ae"));
    var status = statusText();
    assertTrue(status.contains("Changes undone."), status);
    // The Agent pane says the same as the status bar, as it does for a Keep.
    // The status text holds the bar's other parts after the message, such as the caret's line.
    var said = status.split(" \\| ")[0];
    assertTrue(said.startsWith("Changes undone."), said);
    assertTrue(ui(() -> showsText(view.agentPanelForTest(), said)), status);
    assertTrue(status.contains("saved as checkpoint"), status);
    assertFalse(status.contains("/"), "no path in the status: " + status);
    assertNotNull(status);
  }

  @Test
  void theAgentsUndoneVersionIsRecoveredByItsNumberAndTheUndoneFilesAreKeptInTurn()
      throws Exception {
    agentMovesTheArea();
    run("proposal.reject");
    until(() -> !view.proposals().isOpen() && !proposals(view.proposals()).busy());
    assertEquals(GATE, read("gate.ae"));

    var offered = new ArrayList<Long>();
    var shown = new ArrayList<org.assemblyengine.studio.checkpoint.CheckpointStore.Recovery>();
    var backups = new ArrayList<Long>();
    SwingUtilities.invokeAndWait(() ->
        proposals(view.proposals())
            .recoveryForTest(
                saved -> {
                  saved.forEach(copy -> offered.add(copy.id()));
                  return java.util.Optional.of(saved.getFirst().id());
                },
                (recovery, backup) -> {
                  shown.add(recovery);
                  backups.add(backup);
                  return true;
                }));
    assertNull(ui(() -> view.unavailableReason("checkpoint.recover")));
    run("checkpoint.recover");
    until(() -> !shown.isEmpty() && !proposals(view.proposals()).busy());
    until(() -> MOVED.equals(read("gate.ae")));
    assertEquals(List.of("gate.ae"), shown.getFirst().plan().written());
    var status = statusText();
    assertTrue(
        status.contains(
            "Checkpoint "
                + offered.getFirst()
                + " recovered. Your files from before are saved as checkpoint "
                + backups.getFirst()),
        status);

    // The copy kept before the recovery is offered next, newest first, and puts the undo back.
    shown.clear();
    run("checkpoint.recover");
    until(() -> !shown.isEmpty() && !proposals(view.proposals()).busy());
    until(() -> GATE.equals(read("gate.ae")));
    assertEquals(backups.getFirst(), offered.get(1), "the newest copy is first");
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void pictures(Theme theme) throws Exception {
    if (theme != Theme.DARK) {
      SwingUtilities.invokeAndWait(view::dispose);
      openWindow(theme);
    }
    var pane = proposals(view.proposals()).pane();
    SwingUtilities.invokeAndWait(() -> view.selectElementForTest("gate"));
    agentMovesTheArea();
    var size = new java.awt.Dimension(1440, 900);
    var deadline = System.nanoTime() + 20_000_000_000L;
    boolean drawn = false;
    while (!drawn && System.nanoTime() < deadline) {
      drawn =
          ui(() -> {
            view.setSize(size);
            var image =
                new java.awt.image.BufferedImage(
                    size.width, size.height, java.awt.image.BufferedImage.TYPE_INT_RGB);
            var g = image.createGraphics();
            try {
              layout(view);
              view.printAll(g);
            } finally {
              g.dispose();
            }
            return view.view3dPane().comparisonDrawn();
          });
      if (!drawn) Thread.sleep(20);
    }
    assertTrue(drawn);
    var unchecked = "The engine has not checked the proposed files.";
    assertTrue(ui(() -> showsText(pane.component(), unchecked)));
    assertTrue(
        ui(() -> showsText(view.view3dPane(), unchecked)),
        "The comparison and the decision must report the same check");
    ReviewScreenshotTest.shoot("review-agent-workspace", theme, view, size);
    ReviewScreenshotTest.shoot(
        "review-agent", theme, pane.component(), new java.awt.Dimension(460, 700));
    ReviewScreenshotTest.shoot(
        "review-agent-narrow", theme, pane.component(), new java.awt.Dimension(340, 640));

    run("proposal.accept");
    until(() -> !view.proposals().isOpen() && !proposals(view.proposals()).busy());
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of("gate.ae")));
    until(() -> view.editorPanel().selectPath(Path.of("gate.ae")) && !view.editorPanel().isBusy());
    undoKeptChanges();
    until(() -> view.proposals().isOpen() && proposals(view.proposals()).pane().showingAgent());
    ReviewScreenshotTest.shoot(
        "review-agent-reopened", theme, pane.component(), new java.awt.Dimension(460, 700));
  }

  private void undoKeptChanges() throws Exception {
    until(() -> {
      if (view.editorPanel().designHistoryReason(false) != null) return false;
      var editor = view.editorPanel().selectedEditor().area();
      assertEquals("Undo Keep agent changes", view.historyActionName(false, editor));
      try (var focus = new DesignEditUndoTest.Focus()) {
        focus.press(editor, "edit.undo");
      }
      return true;
    });
  }

  @Test
  void aMovedShapeMarksItsExactSpanOnEachSide() throws Exception {
    var changes =
        org.assemblyengine.studio.shapes.AddressChanges.compare(
            java.util.Map.of("gate", reply("gate", areas(span(96, 106)))),
            java.util.Map.of("gate", reply("gate", areas(span(97, 107)))),
            name -> true);

    var marks = ReviewTestHooks.marks(changes);

    assertEquals(List.of(changes.getFirst().before().orElseThrow()), marks.before());
    assertEquals(List.of(changes.getFirst().after().orElseThrow()), marks.after());
  }
}
