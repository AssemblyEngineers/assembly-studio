package org.assemblyengine.studio.workspace.review;

import java.awt.Component;
import java.awt.GraphicsEnvironment;
import java.awt.KeyboardFocusManager;
import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.CommandPalette;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.shapes.DesignAddress;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.site.ElementLocation;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.jspecify.annotations.Nullable;

/// Where the builder was when Review opened, and the way back there once a decision closes it.
///
/// A decision changes files, not the place the builder was working, so closing Review returns to
/// that place: its task pane, element, address, caret and keyboard focus. The return holds only
/// while every move since it was remembered belongs to Review, which [ReviewNavigation] decides.
/// The focus return is queued on the event thread and dies with the window: after [#close] nothing
/// it queued moves focus.
final class ReviewReturn {
  /// What of the window the return reads and moves.
  interface Panes {
    /// Brings a pane to the front of its region, without moving focus into it.
    void showPane(String id);

    /// The selected right-column tab, without considering keyboard focus.
    @Nullable String selectedTaskPane();

    /// Brings a pane to the front and puts keyboard focus in it.
    void focusPane(String id);

    /// The address inside the selected element that is current, or null.
    @Nullable ShapeId currentAddress();

    /// Selects an address in the Inspector and the preview without taking keyboard focus, and keeps
    /// it selected through the reload of the element's members that a decision causes.
    void showAddress(DesignAddress address);

    /// Tells the window that what the commands can do may have changed.
    void changed();
  }

  /// Where the builder was when Review opened, caret included.
  private record Place(
      @Nullable String pane,
      @Nullable String element,
      @Nullable Path file,
      int line,
      @Nullable ShapeId address,
      WeakReference<Component> focus,
      @Nullable Path caretFile,
      int caretLine,
      int caretColumn) {
    Place withFocus(@Nullable Component next) {
      return new Place(
          pane,
          element,
          file,
          line,
          address,
          new WeakReference<>(next),
          caretFile,
          caretLine,
          caretColumn);
    }
  }

  /// The return a closing review computed before anything was cleared, finished once the review's
  /// pane, scene and comparison have been taken down.
  interface Closing {
    void finish();
  }

  private static final Closing NOTHING = () -> {};

  private final ReviewNavigation navigation;
  private final EditorPanel editor;
  private final ElementSelection selection;
  private final LanguageServer lsp;
  private final Supplier<List<Path>> designFiles;
  private final Predicate<Component> reviewOwns;
  private final BooleanSupplier returnAvailable;
  private final Panes panes;
  private final ReviewComparison comparison;
  private @Nullable Place place;
  private ReviewNavigation.@Nullable Revision endingAt;
  private boolean closed;

  /// @param designFiles the site's design files, to place an element by its declaration
  /// @param reviewOwns whether a focused component belongs to Review or the agent, where a decision
  ///   is made, rather than to the work Review interrupted
  /// @param returnAvailable whether the displayed review is one that returns when it closes
  ReviewReturn(
      ReviewNavigation navigation,
      EditorPanel editor,
      ElementSelection selection,
      LanguageServer lsp,
      Supplier<List<Path>> designFiles,
      Predicate<Component> reviewOwns,
      BooleanSupplier returnAvailable,
      Panes panes,
      ReviewComparison comparison) {
    this.navigation = navigation;
    this.editor = editor;
    this.selection = selection;
    this.lsp = lsp;
    this.designFiles = designFiles;
    this.reviewOwns = reviewOwns;
    this.returnAvailable = returnAvailable;
    this.panes = panes;
    this.comparison = comparison;
  }

  /// Remembers where the builder is, then brings Review forward, with keyboard focus when `focus`,
  /// and resumes its comparison once the navigation it starts is Review's own.
  void showReview(boolean focus) {
    remember();
    navigation.activate(() -> {
      if (focus) panes.focusPane("review");
      else panes.showPane("review");
      comparison.resume();
    });
  }

  /// Remembers where the builder is, unless a place is already remembered.
  void remember() {
    if (place != null) return;
    var element = selection.current();
    var file = selection.file();
    int line = 0;
    if (element != null) {
      var location = reviewElement(element, file);
      if (location != null) {
        file = location.file();
        line = location.line();
      } else {
        if (file == null) file = editor.currentFile();
        if (file != null && file.equals(editor.currentFile())) line = editor.caretLine();
      }
    }
    place =
        new Place(
            panes.selectedTaskPane(),
            element,
            file,
            line,
            panes.currentAddress(),
            new WeakReference<>(workFocus()),
            editor.currentFile(),
            editor.caretLine(),
            editor.caretColumn());
    navigation.opened();
  }

  private @Nullable ElementLocation reviewElement(String name, @Nullable Path file) {
    for (var element : lsp.elements()) {
      if (!element.name().equals(name)) continue;
      var location = ElementLocation.from(element, designFiles.get()).orElse(null);
      if (location != null && (file == null || file.equals(location.file()))) return location;
    }
    return null;
  }

  /// Where the builder was working when Review opened: not Review and not the agent, which are
  /// where the decision is made, but the editor, preview or Inspector it interrupted.
  private @Nullable Component workFocus() {
    var owner =
        CommandPalette.focusBeforePalette(
            KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner());
    return reviewOwns.test(owner) ? null : owner;
  }

  /// A decision was pressed: the return now waits for exactly this revision of the work.
  void beginDecision() {
    if (place == null || !navigation.ownsLocation()) return;
    var now = workFocus();
    if (now != null) place = place.withFocus(now);
    navigation.trackFocus();
    endingAt = navigation.revision();
  }

  /// The decision ended without closing the review.
  void endDecision() {
    endingAt = null;
    navigation.stopTrackingFocus();
  }

  /// Takes the remembered place out before the review is cleared, which must happen first because
  /// whether the review returns reads what it displays. [Closing#finish] then moves back.
  Closing closing() {
    var previous = place;
    var expected = prepare();
    place = null;
    endingAt = null;
    navigation.ended();
    // Nothing is expected back unless a place was remembered.
    if (expected == null || previous == null) return NOTHING;
    return () -> {
      if (!stillCurrent(expected) || !restoreLocation(previous, expected))
        navigation.stopTracking(expected);
    };
  }

  private ReviewNavigation.@Nullable Revision prepare() {
    if (closed
        || place == null
        || !navigation.ownsLocation()
        || !returnAvailable.getAsBoolean()
        || endingAt != null && !stillCurrent(endingAt)) {
      navigation.stopTrackingFocus();
      return null;
    }
    if (endingAt == null) navigation.trackFocus();
    return navigation.revision();
  }

  private boolean stillCurrent(ReviewNavigation.Revision expected) {
    return !closed && navigation.matches(expected);
  }

  private boolean restoreLocation(Place previous, ReviewNavigation.Revision expected) {
    panes.changed();
    if (!stillCurrent(expected)) return false;
    if (previous.pane() != null && !previous.pane().equals("review")) {
      panes.showPane(previous.pane());
      if (closed || !navigation.matchesPaneChange(expected)) return false;
    }
    if (!restoreSource(previous, navigation.revision())) return false;
    restoreFocus(previous.focus().get(), navigation.revision());
    return true;
  }

  private boolean restoreSource(Place previous, ReviewNavigation.Revision active) {
    if (!restoreElement(previous) || closed || !navigation.stillReturning(active)) return false;
    long selected = selection.navigationRevision();
    selection.select(previous.element(), previous.file());
    if (closed
        || selection.navigationRevision() > selected + 1
        || !navigation.stillReturning(active)) return false;
    if (previous.caretFile() != null
        && !editor.restoreOpenElement(
            previous.caretFile(), previous.caretLine(), previous.caretColumn())) return false;
    if (closed || !navigation.stillReturning(active)) return false;
    if (previous.element() != null && previous.address() != null)
      panes.showAddress(new DesignAddress(previous.element(), previous.address()));
    return !closed && navigation.stillReturning(active);
  }

  private boolean restoreElement(Place previous) {
    if (previous.element() == null) return true;
    var location = lsp.designCurrent() ? reviewElement(previous.element(), previous.file()) : null;
    if (location != null) return editor.restoreOpenElement(location.file(), location.line(), 1);
    return previous.file() == null
        || editor.restoreOpenElement(previous.file(), previous.line(), 1);
  }

  private void restoreFocus(@Nullable Component target, ReviewNavigation.Revision expected) {
    var keys = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    if (GraphicsEnvironment.isHeadless() && !(keys instanceof FocusReturn.Grants)) {
      navigation.stopTracking(expected);
      return;
    }
    SwingUtilities.invokeLater(() -> {
      try {
        if (!stillCurrent(expected)) return;
        if (target != null && target.isFocusable() && target.isEnabled()) {
          if (keys instanceof FocusReturn.Grants grants) {
            grants.grant(target);
            return;
          }
          if (target.isShowing() && target.requestFocusInWindow()) return;
        }
        panes.focusPane("editor");
      } finally {
        navigation.stopTracking(expected);
      }
    });
  }

  /// The window closed: nothing remembered returns, and a queued focus return does nothing.
  void close() {
    closed = true;
    place = null;
    navigation.ended();
    endDecision();
  }
}
