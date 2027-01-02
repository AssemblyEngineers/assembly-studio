package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.SolvePreviewSteps.find;
import static org.assemblyengine.studio.workspace.SolvePreviewSteps.send;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.awt.KeyboardFocusManager;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/// The list of the solve preview in a window with native focus: where the keys go when it is read
/// again, and how long findings and names fit the card.
class SolvePreviewListWindowTest {
  private static final String PLACE =
      "districts/north_harbour/waterfront/retaining_walls/upper_terrace/segments/"
          + "second/the_long_retaining_wall.ae";

  private final AtomicReference<SolveContent> content = new AtomicReference<>();
  private final AtomicInteger starts = new AtomicInteger();
  private SolvePreview preview;
  private JTextField outside;
  private JFrame frame;

  @BeforeEach
  void open() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless());
    edt(() -> {
      StudioTheme.install(Theme.DARK);
      var workspace = new JPanel(new BorderLayout());
      outside = new JTextField();
      workspace.add(outside, BorderLayout.SOUTH);
      preview = new SolvePreview(workspace, () -> false, listener -> () -> {}, () -> {});
      frame = new JFrame("Solve preview list");
      frame.setContentPane(preview);
      frame.setSize(900, 500);
      frame.setVisible(true);
      frame.toFront();
      return null;
    });
  }

  @AfterEach
  void close() throws Exception {
    if (frame == null) return;
    edt(() -> {
      preview.dispose();
      frame.dispose();
      return null;
    });
  }

  // Plant: a list read again sends the keys behind the card, where Enter and Esc no longer reach
  // it; or it puts them on another line that says the same.
  @Test
  void theKeysStayOnTheLineThatHadThemWhileItIsThere() throws Exception {
    show(refused("Twice.", "Twice.", "Once."));
    var second = line(1);
    focus(second);
    show(refused("New.", "Twice.", "Twice.", "Once."));
    until("keep the keys on the second of the two", () -> focused() == lineNow(2));

    show(refused("New."));
    until("move the keys to Cancel, as Solve is off", () -> focused() == control("Cancel"));
  }

  // Plant: a line that goes leaves the keys on Cancel although the card can start the solve.
  @Test
  void theKeysGoToSolveWhenTheirLineGoesAndTheSolveCanStart() throws Exception {
    show(unlisted("Asking the engine for the solve order…"));
    focus(edt(() -> find(card(), "solvePreviewEmpty")));
    show(rows("trunk"));
    until("move the keys to Solve", () -> focused() == control("Start"));
  }

  // Plant: reading the list again takes the keys from wherever the builder has them.
  @Test
  void keysOutsideTheListStayWhereTheyAre() throws Exception {
    show(refused("Once."));
    // The card asks for the keys as it opens, which must not arrive after they are moved.
    until("give the card the keys", () -> focused() == control("Cancel"));
    focus(outside);
    show(refused("Once.", "Twice."));
    Thread.sleep(200);
    assertEquals(outside, edt(SolvePreviewListWindowTest::focused));
  }

  // Plant: the reason under the list had the keys and goes, and they go behind the card.
  @Test
  void theKeysGoToSolveWhenTheReasonThatHadThemGoes() throws Exception {
    show(refused("Once."));
    focus(edt(() -> find(card(), "solvePreviewReason")));
    show(rows("trunk"));
    until("move the keys to Solve", () -> focused() == control("Start"));
  }

  // Plant: with another window active the line that had the keys is not known, and a list read
  // again leaves them behind the card.
  @Test
  void theKeysAreKeptForTheCardWhileAnotherWindowIsActive() throws Exception {
    show(refused("Once.", "Twice."));
    focus(line(1));
    elsewhere(refused("New.", "Twice."));
    until("come back to the same line", () -> focused() == lineNow(1));

    elsewhere(rows("trunk"));
    until("come back to Solve, as the line has gone", () -> focused() == control("Start"));

    show(refused("Once."));
    focus(edt(() -> find(card(), "solvePreviewReason")));
    elsewhere(rows("trunk"));
    until("come back to Solve, as the reason has gone", () -> focused() == control("Start"));
  }

  // Plant: Enter on a focused finding stops at its text and never reaches the card.
  @Test
  void enterOnAFindingStartsTheSolveThatCanStart() throws Exception {
    show(
        new SolveContent(
            "Solve",
            "Note.",
            List.of(),
            List.of(finding("Only said.", null, null)),
            "",
            "ae",
            null));
    focus(line(0));
    edt(() -> {
      send(focused(), KeyEvent.KEY_PRESSED, KeyEvent.VK_ENTER);
      return null;
    });
    until("start the solve", () -> starts.get() == 1);
  }

  // Plants: a finding reached with Tab stays past the edge of the list, above or below; it shows
  // without the line that says where it is.
  @Test
  void aFocusedFindingAndItsPlaceScrollIntoView() throws Exception {
    show(refused(many()));
    assertEquals(0, edt(() -> ((JComponent) lineNow(39)).getVisibleRect().height));
    focus(line(39));
    until("scroll down to it", () -> inView(lineNow(39)) && inView(place(39)));
    focus(line(5));
    until("scroll up to it", () -> inView(lineNow(5)) && inView(place(5)));
  }

  // Plant: a finding keeps the keys as the list is read again, and is left out of view where it has
  // moved to.
  @Test
  void theListFollowsTheFindingThatHasTheKeysWhenItIsReadAgain() throws Exception {
    var said = new ArrayList<>(List.of(many()));
    show(refused(many()));
    focus(line(39));
    until("scroll to it", () -> inView(lineNow(39)));
    said.add(20, said.removeLast());
    show(refused(said.toArray(String[]::new)));
    until(
        "follow it to the middle",
        () -> focused() == lineNow(20) && inView(lineNow(20)) && inView(place(20)));
  }

  // Plants: a long name pushes its reason and mark out of the card; the name is cut and nothing
  // gives all of it.
  @Test
  void aLongElementNameGivesWayToItsReasonAndMark() throws Exception {
    var name = "north_harbour_retaining_wall_upper_terrace_segment_".repeat(3) + "two";
    show(
        new SolveContent(
            "Solve",
            "Note.",
            List.of(
                new SolveContent.Row(
                    name,
                    "The design or the ground changed since the last solve",
                    "Out of date.",
                    false,
                    "No solver")),
            List.of(),
            "",
            "ae",
            null));
    edt(() -> {
      var label = (JLabel) find(card(), "solvePreviewElement");
      assertTrue(label.getWidth() < label.getPreferredSize().width, "the name is shortened");
      assertTrue(label.getWidth() > 100, "but not away: " + label.getWidth());
      assertEquals(name, label.getToolTipText());
      assertEquals(name, label.getAccessibleContext().getAccessibleName());
      for (var part : new String[] {"solvePreviewElementReason", "solvePreviewElementProblem"}) {
        var after = (JLabel) find(card(), part);
        assertEquals(after.getPreferredSize().width, after.getWidth(), part);
        assertEquals(after.getWidth(), after.getVisibleRect().width, part);
      }
      return null;
    });
  }

  // Plants: a long place loses its file and line at the card's edge; the list grows wider than the
  // card instead; widening the card again leaves the place cut.
  @Test
  void aLongPlaceKeepsItsFileAndLine() throws Exception {
    show(
        new SolveContent(
            "Solve", "Note.", List.of(), List.of(finding("Said.", PLACE, 12L)), "", "ae", null));
    var full = "AE3003 · " + PLACE + ":12";
    edt(() -> {
      var place = (JLabel) find(card(), "solvePreviewFindingCode");
      var text = place.getText();
      assertTrue(text.startsWith("AE3003 · "), text);
      assertTrue(text.endsWith("…/the_long_retaining_wall.ae:12"), text);
      assertTrue(place.getFontMetrics(place.getFont()).stringWidth(text) <= place.getWidth(), text);
      assertEquals(
          place.getWidth(), place.getVisibleRect().width, "the list is as wide as the card");
      assertEquals(full, place.getToolTipText());
      assertEquals(full, place.getAccessibleContext().getAccessibleName());
      return null;
    });
    edt(() -> {
      frame.setSize(420, 500);
      return null;
    });
    until(
        "cut it further",
        () ->
            placeText().endsWith("…/the_long_retaining_wall.ae:12")
                && placeText().length() < full.length() - 60);
    var narrow = edt(this::placeText);
    edt(() -> {
      frame.setSize(900, 500);
      return null;
    });
    until("give it its room back", () -> placeText().length() > narrow.length());
  }

  /// Gives another window the keys, reads the preview again as `next`, and comes back.
  private void elsewhere(SolveContent next) throws Exception {
    var field = new JTextField(20);
    var other =
        edt(() -> {
          var window = new JFrame("Elsewhere");
          window.add(field);
          window.pack();
          window.setVisible(true);
          window.toFront();
          return window;
        });
    try {
      until(
          "move to the other window",
          () -> {
            other.toFront();
            field.requestFocus();
            return focused() == field;
          });
      show(next);
    } finally {
      edt(() -> {
        other.dispose();
        return null;
      });
    }
    until(
        "come back",
        () -> {
          if (!frame.isActive()) frame.toFront();
          return frame.isActive();
        });
  }

  private static String[] many() {
    var said = new String[40];
    for (int i = 0; i < said.length; i++) said[i] = "Finding number " + i + ".";
    return said;
  }

  private static boolean inView(Component line) {
    var shown = (JComponent) line;
    return shown.getHeight() > 0 && shown.getVisibleRect().height == shown.getHeight();
  }

  /// The line that says where finding `at` is.
  private Component place(int at) {
    var found = new ArrayList<Component>();
    named(card(), "solvePreviewFindingCode", found);
    return found.get(at);
  }

  private static void named(Component root, String name, List<Component> found) {
    if (name.equals(root.getName())) found.add(root);
    if (root instanceof Container container)
      for (var child : container.getComponents()) named(child, name, found);
  }

  private String placeText() {
    return ((JLabel) find(card(), "solvePreviewFindingCode")).getText();
  }

  private void show(SolveContent next) throws Exception {
    content.set(next);
    edt(() -> {
      if (preview.waiting()) preview.refresh();
      else preview.ask(content::get, starts::incrementAndGet, () -> {}, () -> false);
      return null;
    });
    // The list is laid out and the keys are moved in events of their own.
    SwingUtilities.invokeAndWait(() -> {});
  }

  private static SolveContent refused(String... said) {
    var findings = new ArrayList<EngineFinding>();
    for (var message : said) findings.add(finding(message, null, null));
    return new SolveContent(
        "Solve", "Note.", List.of(), findings, "", "ae", "The engine would refuse this solve.");
  }

  private static SolveContent unlisted(String why) {
    return new SolveContent("Solve", "Note.", List.of(), List.of(), why, "ae", null);
  }

  private static SolveContent rows(String element) {
    return new SolveContent(
        "Solve",
        "Note.",
        List.of(new SolveContent.Row(element, null, null, false, null)),
        List.of(),
        "",
        "ae",
        null);
  }

  private static EngineFinding finding(String message, String path, Long line) {
    return new EngineFinding("AE3003", "refused", message, path, line, null, null);
  }

  private Component card() {
    return SolvePreviewSteps.showing(preview).orElseThrow();
  }

  private Component line(int at) throws Exception {
    return edt(() -> lineNow(at));
  }

  private Component lineNow(int at) {
    var found = new ArrayList<Component>();
    collect(find(card(), "solvePreviewElements"), found);
    return found.get(at);
  }

  private static void collect(Component root, List<Component> found) {
    if (root instanceof JTextComponent) found.add(root);
    if (root instanceof Container container && !(root instanceof JViewport))
      for (var child : container.getComponents()) collect(child, found);
  }

  private Component control(String which) {
    return find(card(), "solvePreview" + which);
  }

  private void focus(Component target) throws Exception {
    until(
        "move the keys",
        () -> {
          target.requestFocusInWindow();
          return focused() == target;
        });
  }

  private static Component focused() {
    return KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
  }

  private void until(String what, Callable<Boolean> condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
    while (!edt(condition)) {
      assertTrue(
          System.nanoTime() < deadline,
          () -> "Timed out waiting to " + what + ". The keys are on " + focused());
      Thread.sleep(20);
    }
  }
}
