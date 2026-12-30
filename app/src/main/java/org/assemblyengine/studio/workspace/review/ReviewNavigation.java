package org.assemblyengine.studio.workspace.review;

import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.beans.PropertyChangeListener;
import java.lang.ref.WeakReference;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.CommandPalette;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.jspecify.annotations.Nullable;

/// Review can temporarily move the source or selection it interrupted. The saved location is valid
/// only while each intervening move belongs to Review. Finishing a decision takes a second, exact
/// revision because even another Review interaction can supersede that return.
final class ReviewNavigation {
  record Location(
      long sourceIntent, long authoringCaret, long elementSelection, @Nullable String taskPane) {
    boolean sameWork(Location other) {
      return sourceIntent == other.sourceIntent
          && authoringCaret == other.authoringCaret
          && elementSelection == other.elementSelection;
    }
  }

  record Revision(
      EditorPanel.SourceRevision source,
      Location location,
      long visit,
      long focusRevision,
      boolean windowFocused) {}

  private final EditorPanel editor;
  private final ElementSelection selection;
  private final Supplier<@Nullable String> taskPane;
  private final PropertyChangeListener focusListener =
      event -> {
        if (event.getNewValue() instanceof Component target) noteFocus(target);
      };
  private @Nullable Location reviewLocation;
  private boolean reviewing;
  private boolean revealing;
  private boolean confirming;
  private long visit;
  private @Nullable KeyboardFocusManager keys;
  private WeakReference<Component> lastFocus = new WeakReference<>(null);
  private long focusRevision;

  ReviewNavigation(
      EditorPanel editor, ElementSelection selection, Supplier<@Nullable String> taskPane) {
    this.editor = editor;
    this.selection = selection;
    this.taskPane = taskPane;
  }

  void opened() {
    reviewing = true;
    visit++;
    reviewLocation = location();
  }

  void activate(Runnable show) {
    visit++;
    var current = location();
    // Returning to Review from another pane resumes its comparison if the work stayed put.
    if (reviewLocation != null && reviewLocation.sameWork(current)) reviewLocation = current;
    reveal(show);
  }

  void ended() {
    reviewing = false;
    reviewLocation = null;
  }

  boolean ownsLocation() {
    return reviewLocation != null && reviewLocation.equals(location());
  }

  /// Rebase only a location Review still owns. Resuming the comparison after outside navigation
  /// must never revive the original return.
  void reveal(Runnable show) {
    if (revealing) {
      show.run();
      return;
    }
    if (!ownsLocation()) reviewLocation = null;
    var before = reviewLocation;
    long currentVisit = visit;
    revealing = true;
    try {
      show.run();
    } finally {
      revealing = false;
    }
    if (before != null && visit == currentVisit && reviewLocation == before)
      reviewLocation = location();
  }

  void revealSource(Runnable open) {
    if (!reviewing) {
      open.run();
      return;
    }
    var reveal = new SourceReveal(visit);
    reveal(() -> editor.presentNavigationThrough(reveal::show, open));
    reveal.origin = location();
  }

  private final class SourceReveal {
    private final long owner;
    private @Nullable Location origin;

    private SourceReveal(long owner) {
      this.owner = owner;
    }

    private boolean show(Runnable placement) {
      if (!reviewing || owner != visit || origin == null || !origin.equals(location()))
        return false;
      reveal(placement);
      return true;
    }
  }

  private Location location() {
    return new Location(
        editor.selectionGeneration(),
        editor.authoringCaretRevision(),
        selection.navigationRevision(),
        taskPane.get());
  }

  Revision revision() {
    return new Revision(editor.sourceRevision(), location(), visit, focusRevision, windowFocused());
  }

  void trackFocus() {
    stopTrackingFocus();
    keys = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    lastFocus = new WeakReference<>(CommandPalette.focusBeforePalette(keys.getFocusOwner()));
    keys.addPropertyChangeListener("focusOwner", focusListener);
  }

  boolean confirm(BooleanSupplier ask) {
    confirming = true;
    try {
      return ask.getAsBoolean();
    } finally {
      confirming = false;
    }
  }

  private void noteFocus(Component target) {
    // Menus and the palette can temporarily cover the control that invoked a decision.
    var owner = CommandPalette.focusBeforePalette(target);
    if (confirming && SwingUtilities.getAncestorOfClass(DialogScaffold.class, owner) != null)
      return;
    if (lastFocus.get() == owner) return;
    // Once superseded, returning to the same control cannot revive the old focus request.
    stopTrackingFocus();
  }

  boolean matches(Revision expected) {
    return keys == KeyboardFocusManager.getCurrentKeyboardFocusManager()
        && expected.equals(revision());
  }

  boolean matchesPaneChange(Revision expected) {
    return sameActivation(expected)
        && expected.source().equals(editor.sourceRevision())
        && expected.location().elementSelection() == selection.navigationRevision();
  }

  /// An inline return can move the tab, caret and element itself. A fresh navigation intent,
  /// authoring caret move or focus change still takes precedence over the rest of that return.
  boolean stillReturning(Revision expected) {
    return sameActivation(expected)
        && Objects.equals(expected.location().taskPane(), taskPane.get());
  }

  private boolean sameActivation(Revision expected) {
    return keys == KeyboardFocusManager.getCurrentKeyboardFocusManager()
        && expected.visit() == visit
        && expected.focusRevision() == focusRevision
        && expected.windowFocused() == windowFocused()
        && expected.location().sourceIntent() == editor.selectionGeneration()
        && expected.location().authoringCaret() == editor.authoringCaretRevision();
  }

  private boolean windowFocused() {
    return keys != null && keys.getFocusedWindow() != null;
  }

  void stopTracking(Revision expected) {
    if (expected.focusRevision() == focusRevision) stopTrackingFocus();
  }

  void stopTrackingFocus() {
    if (keys != null) keys.removePropertyChangeListener("focusOwner", focusListener);
    keys = null;
    lastFocus.clear();
    focusRevision++;
  }
}
