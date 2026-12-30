package org.assemblyengine.studio.workspace.inspector;

import java.awt.BorderLayout;
import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.jspecify.annotations.Nullable;

/// Whether the Inspector holds an element of its own, and the bar that says so.
///
/// Only an [ElementSelection.Origin#PICKED] selection replaces a held element, and a held element
/// that leaves the design is reported where it was, never exchanged for another. This class decides
/// what each change means for the hold; the Inspector still shows the element it names, so the
/// order of a refresh stays in one place.
final class HeldElement {
  private static final String FOLLOW_SELECTION = "view.inspector-follow";

  /// What a pick or a return to the selection asks the Inspector to show.
  ///
  /// @param element the element to show, or null for none
  /// @param subjectChanged whether the host should hear that the held subject became another
  ///   element
  record Change(@Nullable String element, boolean subjectChanged) {}

  private final ElementSelection selection;
  private InspectorHold hold = InspectorHold.FOLLOWING;
  private Runnable subjectChanged = () -> {};
  private final Consumer<Boolean> selectionShown;
  private final JPanel bar = new StudioPanel(new BorderLayout());
  private final JLabel note = Ui.small("", "text-secondary");
  private final Prose problem = Prose.small("", "warning-text");

  /// @param actions runs the Follow selection command by its action id
  /// @param selectionShown hears, each time the bar is brought up to date, whether the selected
  ///   element is the one shown, so the parts of the pane that describe the selection can hide
  HeldElement(
      ElementSelection selection, Consumer<String> actions, Consumer<Boolean> selectionShown) {
    this.selection = selection;
    this.selectionShown = selectionShown;
    buildBar(actions);
  }

  private void buildBar(Consumer<String> actions) {
    int inset = PaneContent.inset();
    bar.setOpaque(false);
    bar.setName("inspectorHold");
    bar.getAccessibleContext().setAccessibleName("Held element");
    note.setName("inspectorHoldNote");
    problem.setName("inspectorHoldProblem");
    problem.setVisible(false);
    bar.setBorder(Ui.pad(StudioTheme.px("space-4"), inset, 0, inset));
    // The note and the problem both tell the builder to follow the selection, so the command that
    // does it sits on the note's line, where Tab reaches it before the settings.
    JButton follow = Buttons.link("Follow selection", Buttons.Height.COMPACT);
    follow.setName("inspectorFollowSelection");
    follow.putClientProperty("studio.actionId", FOLLOW_SELECTION);
    follow
        .getAccessibleContext()
        .setAccessibleDescription("Show the selected element and follow the selection again.");
    follow.addActionListener(event -> actions.accept(FOLLOW_SELECTION));
    var line = new StudioPanel(new BorderLayout(StudioTheme.px("space-6"), 0));
    line.setOpaque(false);
    line.add(note, BorderLayout.CENTER);
    line.add(follow, BorderLayout.LINE_END);
    bar.add(line, BorderLayout.NORTH);
    bar.add(problem, BorderLayout.CENTER);
    bar.setVisible(false);
  }

  /// The bar above the element's facts, hidden while the pane follows the selection.
  JComponent bar() {
    return bar;
  }

  boolean following() {
    return hold instanceof InspectorHold.Following;
  }

  InspectorHold state() {
    return hold;
  }

  /// The element a held pane keeps, or empty while it follows or waits for one.
  Optional<String> element() {
    return Optional.ofNullable(held()).map(ElementSelection.Pick::element);
  }

  private ElementSelection.@Nullable Pick held() {
    return hold instanceof InspectorHold.Holding holding ? holding.element() : null;
  }

  /// The element the pane should show: the held one, or else the selection.
  @Nullable String subject() {
    var held = held();
    return held == null ? selection.current() : held.element();
  }

  @Nullable Path subjectFile() {
    var held = held();
    return held == null ? selection.file() : held.file();
  }

  /// Whether the selected element is the one shown, so the selection's solve facts describe it. An
  /// element of the held one's name in another file is read apart: it moved there, or it is another
  /// element. A side that names no file is matched by name alone.
  boolean selectedIsShown() {
    var held = held();
    if (held == null) return true;
    var file = selection.file();
    return held.element().equals(selection.current())
        && (held.file() == null || file == null || held.file().equals(file));
  }

  /// Runs when a pick replaces the held element or the pane returns to the selection. A selection
  /// change while following reaches the host through the selection itself.
  void onSubjectChanged(Runnable listener) {
    subjectChanged = listener;
  }

  /// Tells the host that the held subject became another element.
  void announceSubjectChanged() {
    subjectChanged.run();
  }

  /// Whether a selection change is the pane's to show. A held pane only updates its bar.
  boolean showsSelectionChange() {
    if (hold instanceof InspectorHold.Holding) {
      showHold();
      return false;
    }
    return true;
  }

  /// A pane pinned with nothing shown holds the first element the selection then names.
  void adoptIfWaiting(@Nullable String name) {
    if (hold instanceof InspectorHold.Waiting && name != null) {
      hold = new InspectorHold.Holding(new ElementSelection.Pick(name, selection.file()));
      showHold();
    }
  }

  /// A deliberate pick replaces what a pinned pane holds. A following pane already shows it, and a
  /// pick of the held element changes nothing; both answer null.
  @Nullable Change picked(ElementSelection.Pick pick) {
    if (following()) return null;
    var before = held();
    if (pick.equals(before)) return null;
    hold = new InspectorHold.Holding(pick);
    return new Change(pick.element(), before != null && !before.element().equals(pick.element()));
  }

  /// Keeps `shown` through caret moves, a cleared selection and background reads. With nothing
  /// shown, the pane holds the first element it shows.
  void hold(@Nullable String shown, @Nullable Path shownFile) {
    if (!following()) return;
    hold =
        shown == null
            ? InspectorHold.WAITING
            : new InspectorHold.Holding(new ElementSelection.Pick(shown, shownFile));
    showHold();
  }

  /// Returns to the selection, or answers null when the pane already follows it.
  @Nullable Change follow() {
    if (following()) return null;
    var before = held();
    hold = InspectorHold.FOLLOWING;
    showHold();
    var current = selection.current();
    return new Change(current, before != null && !before.element().equals(current));
  }

  /// Says whether a held element has left the design. Its form stays on show, with any draft in it,
  /// until the builder follows the selection or picks another element.
  boolean keepsMissing(String element, @Nullable Element found, @Nullable String shown) {
    if (!(hold instanceof InspectorHold.Holding holding)) return false;
    boolean missing = found == null;
    if (missing != holding.missing()) {
      hold = new InspectorHold.Holding(holding.element(), missing);
      showHold();
    }
    return missing && element.equals(shown);
  }

  /// States what is held, and which element is selected when that differs, on a single line so a
  /// selection change does not move the settings below. A held element that left the design says so
  /// in words, because its form and any unsaved draft stay in place.
  void showHold() {
    // Every change to the hold, and every selection change while holding, passes through here.
    selectionShown.accept(selectedIsShown());
    bar.setVisible(!following());
    if (!(hold instanceof InspectorHold.Holding holding)) {
      problem.setVisible(false);
      if (hold instanceof InspectorHold.Waiting)
        say("Pinned. The Inspector keeps the next element it shows.");
      return;
    }
    var element = holding.element().element();
    var selected = selection.current();
    String text =
        selected == null
            ? "Held: " + element + ". Nothing is selected."
            : selected.equals(element)
                ? "Held: " + element + "."
                : "Held: " + element + ". Selected: " + selected + ".";
    say(text);
    problem.setVisible(holding.missing());
    if (holding.missing()) {
      problem.setText(
          "Studio can’t find "
              + element
              + " in the design. It may have been renamed or removed."
              + " Follow the selection to show another element.");
    }
  }

  private void say(String text) {
    note.setText(Html.literal(text));
    note.setToolTipText(Html.literal(text));
    note.getAccessibleContext().setAccessibleName(text);
    bar.revalidate();
    bar.repaint();
  }
}
