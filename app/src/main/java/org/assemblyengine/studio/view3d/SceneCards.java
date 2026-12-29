package org.assemblyengine.studio.view3d;

import java.awt.CardLayout;
import java.awt.Component;
import java.util.function.BiConsumer;
import javax.swing.JButton;
import javax.swing.JLabel;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.EmptyState;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// What stands in for the 3D scene when there is no frame to show: the empty card, the slow engine
/// link, the opening and the card that says the site is out of view.
///
/// A graphics failure's card sticks. Once [#graphicsFailed] has run, later empty states keep its
/// title, reason and Show Top action, because the scene cannot come back without a new pane. The
/// pane chooses which card shows, since that reads the opening, the render failure and the
/// outlines.
final class SceneCards {
  /// The cards that can stand in for the scene.
  enum Card {
    EMPTY("empty"),
    SLOW_ENGINE("slow-engine"),
    OPENING("opening"),
    OFF_SITE("off-site");

    private final String key;

    Card(String key) {
      this.key = key;
    }
  }

  private final JLabel emptyTitle = Ui.title("No scene yet");
  private final JLabel emptyText = Ui.small("", "text-secondary");
  private final JButton emptyAction = Buttons.secondary("", Buttons.Height.COMPACT);
  private final EmptyState emptyState = new EmptyState("axes", emptyTitle, emptyText, emptyAction);
  // Says in the middle of the view, as an empty state does, that none of the site is in the frame.
  // The message sits where the scene would be so it stays visible when the view is blank.
  private final JButton offSiteAction =
      Buttons.secondary(Actions.get("view.zoom-reset").name(), Buttons.Height.COMPACT);
  private final EmptyState offSiteState =
      new EmptyState("axes", Ui.title(View3dPane.SITE_OUT_OF_VIEW), null, offSiteAction);
  private final JLabel openingText = Ui.small("", "text-secondary");
  private final JButton openingStop = Buttons.secondary("Cancel", Buttons.Height.COMPACT);
  private final PaneContent opening =
      PaneContent.fill(new EmptyState("axes", null, openingText, openingStop));
  private final StudioPanel cards = new StudioPanel(new CardLayout());
  private Runnable emptyCallback = () -> {};
  private boolean failed;

  /// @param dispatch runs an action by its id, or the fallback when the pane has no actions
  /// @param cancelLoading stops the opening's loading when there are no actions
  /// @param fitToSite brings the site back into view when there are no actions
  /// @param openEngineDetails opens the engine's details from the slow engine link
  SceneCards(
      BiConsumer<String, Runnable> dispatch,
      Runnable cancelLoading,
      Runnable fitToSite,
      Runnable openEngineDetails) {
    emptyAction.setVisible(false);
    emptyAction.addActionListener(event -> emptyCallback.run());
    cards.setOpaque(false);
    openingText.setName("previewOpeningText");
    openingStop.setVisible(false);
    openingStop.setName("previewOpeningStop");
    openingStop.getAccessibleContext().setAccessibleName("Cancel preview loading");
    openingStop.putClientProperty("studio.actionId", PreviewLoading.CANCEL);
    openingStop.addActionListener(event -> dispatch.accept(PreviewLoading.CANCEL, cancelLoading));
    offSiteState.setName("previewSiteOutOfView");
    offSiteAction.setName("previewFitToSite");
    offSiteAction.putClientProperty("studio.actionId", "view.zoom-reset");
    offSiteAction.addActionListener(event -> dispatch.accept("view.zoom-reset", fitToSite));
    cards.add(PaneContent.fill(emptyState), Card.EMPTY.key);
    cards.add(PaneContent.fill(slowEngineLink(openEngineDetails)), Card.SLOW_ENGINE.key);
    cards.add(opening, Card.OPENING.key);
    cards.add(PaneContent.fill(offSiteState), Card.OFF_SITE.key);
  }

  static EmptyState slowEngineLink(Runnable openDetails) {
    var link = Buttons.link(DesignState.SLOW_ENGINE_START, Buttons.Height.COMPACT);
    link.putClientProperty("studio.actionId", "engine.details");
    link.setToolTipText("Show engine details");
    link.getAccessibleContext().setAccessibleDescription("Show engine details");
    link.addActionListener(event -> openDetails.run());
    return new EmptyState("engine", link);
  }

  Component component() {
    return cards;
  }

  /// Whether a graphics failure has taken the empty card.
  boolean failed() {
    return failed;
  }

  /// Says on the empty card why there is nothing to draw. Returns false, changing nothing, after a
  /// graphics failure.
  boolean emptyText(String title, String reason) {
    if (failed) return false;
    emptyTitle.setText(title);
    showEmptyReason(reason);
    emptyState.setIcon("axes", "text-secondary");
    return true;
  }

  void clearEmptyAction() {
    emptyAction.setVisible(false);
    emptyAction.putClientProperty("studio.actionId", null);
  }

  /// Offers `label` on the empty card, which runs `callback`. The action id is for tests, the
  /// loading notice and the command the button stands for.
  void emptyAction(String label, @Nullable String actionId, Runnable callback) {
    emptyCallback = callback;
    emptyAction.setText(label);
    emptyAction.getAccessibleContext().setAccessibleName(label);
    emptyAction.putClientProperty("studio.actionId", actionId);
    emptyAction.setVisible(true);
  }

  /// Changes the empty card's icon, except on a graphics failure's card.
  void emptyIcon(String icon) {
    if (!failed) emptyState.setIcon(icon, "text-secondary");
  }

  /// Takes the empty card for a graphics failure. The caller offers Show Top with [#emptyAction].
  void graphicsFailed() {
    failed = true;
    showEmptyReason("Switch to Top to inspect the design without 3D graphics.");
    emptyTitle.setText("3D view unavailable");
  }

  /// Shows `card` in place of the scene when `shown`, or the scene itself. Returns whether the
  /// empty card appeared or went.
  boolean show(Card card, boolean shown) {
    ((CardLayout) cards.getLayout()).show(cards, card.key);
    cards.setVisible(shown);
    boolean wasEmpty = emptyState.isVisible();
    emptyState.setVisible(shown && card == Card.EMPTY);
    return wasEmpty != emptyState.isVisible();
  }

  /// Whether any card stands in for the scene.
  boolean showing() {
    return cards.isVisible();
  }

  boolean emptyShowing() {
    return emptyState.isVisible();
  }

  boolean openingVisible() {
    return opening.isVisible() && cards.isVisible();
  }

  /// Brings the opening's caption and Cancel, and a Retry on the empty card, up to date. The
  /// footer's loading notice takes both actions while it shows the world's progress.
  ///
  /// @param caption the opening's caption, or null to leave it while the opening is hidden
  void syncOpening(@Nullable String caption, boolean canStop, boolean footerHasProgress) {
    if (caption != null) openingText.setText(caption);
    openingStop.setVisible(canStop && !footerHasProgress);
    if (offersOpeningRetry()) emptyAction.setVisible(!footerHasProgress);
  }

  /// Moves focus between a card's loading action and the footer's when one of them hides.
  void keepLoadingFocus(Component owner, JButton footerCancel, JButton footerRetry) {
    moveLoadingFocus(owner, openingStop, footerCancel);
    if (offersOpeningRetry()) moveLoadingFocus(owner, emptyAction, footerRetry);
  }

  private boolean offersOpeningRetry() {
    return PreviewLoading.RETRY.equals(emptyAction.getClientProperty("studio.actionId"));
  }

  private static void moveLoadingFocus(Component previous, JButton center, JButton footer) {
    if (previous == center && !center.isShowing() && footer.isShowing())
      footer.requestFocusInWindow();
    else if (previous == footer && !footer.isShowing() && center.isShowing())
      center.requestFocusInWindow();
  }

  private void showEmptyReason(String text) {
    emptyText.setText(text);
    emptyText.setVisible(text != null && !text.isEmpty());
  }
}
