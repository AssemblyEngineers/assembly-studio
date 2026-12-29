package org.assemblyengine.studio.view3d;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import javax.swing.Box;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.SolveOwnerText;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.view3d.TileStreamer.PreviewProgress;
import org.assemblyengine.studio.view3d.View3dPane.SelectionNotice;
import org.jspecify.annotations.Nullable;

/// Owns the shared footer slot and the notices that compete for it on the event thread.
///
/// One notice shows at a time, chosen by [#nextNotice] in this order. The order puts what blocks or
/// changes what the builder sees ahead of what explains or suggests, and a notice that names a next
/// step ahead of one that only explains.
///
/// 1. A finding that blocks the design: nothing else is true until it is fixed.
/// 2. An edit being saved, then loading progress: they say the picture is not final yet.
/// 3. A message from the design itself (the address row).
/// 4. The pointer readout, while a gesture has just ended.
/// 5. A saved plan's review notice, then a selection outside the slice or hidden by a setting: each
///    has a recovery action.
/// 6. The owner of a solve: a selected element with no cells is usually waiting for one, so this
///    names the element to go to and explains the empty place better than anything below it.
/// 7. The selection has no place Studio knows of: it explains, and has no action to run.
/// 8. Terrain, asset and slice hints about the view in general.
final class PreviewNotices {
  private static final String CHOOSE_ASSETS = "scene.choose-assets";
  private static final String SHOW_SELECTION = "view.show-selection";
  static final String TOGGLE_BURIED = "scene.toggle-see-through";

  /// What the terrain row says, and the label of its one action, which turns see-through on or off.
  record TerrainNotice(String message, String label) {
    static final TerrainNotice BELOW_TERRAIN =
        new TerrainNotice("Selected cells are below terrain.", Actions.get(TOGGLE_BURIED).name());
    static final TerrainNotice SEE_THROUGH =
        new TerrainNotice("Nearby terrain is partly transparent.", "Hide buried cells");

    /// The notice while see-through shows an element.
    ///
    /// @param extension the module whose request shows it, or null when the user chose it
    static TerrainNotice through(String element, @Nullable String extension) {
      var told = "terrain in front of " + element + " partly transparent.";
      String message;
      if (extension == null) message = "Terrain in front of " + element + " is partly transparent.";
      else if (extension.isEmpty()) message = "An extension made " + told;
      else
        message =
            Character.toUpperCase(extension.charAt(0)) + extension.substring(1) + " made " + told;
      return new TerrainNotice(message, SEE_THROUGH.label);
    }
  }

  private record AssetCopy(String status, String action) {}

  record Context(
      ViewMode mode,
      boolean opening,
      boolean hasTools,
      boolean gripReadout,
      boolean pathEditHint,
      boolean readoutLeads,
      boolean drawing,
      DesignState.@Nullable Facts design) {
    boolean sliced() {
      return mode == ViewMode.PLAN || mode == ViewMode.ELEVATION;
    }
  }

  private static final long ANNOUNCE_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(10);
  private final JComponent owner;
  private final SlicePane slices;
  private final BiConsumer<String, Runnable> dispatch;
  private final PreviewLoading loading = new PreviewLoading();
  private final JPanel slot = new StudioPanel(new BorderLayout());
  private final JPanel address = new StudioPanel(new BorderLayout());
  private boolean designFinding;

  private final Prose progressText = Prose.small("", "text-secondary");
  private final JButton cancelLoading = Buttons.secondary("Cancel loading", Buttons.Height.COMPACT);
  private final JButton retryLoading = Buttons.secondary("Retry", Buttons.Height.COMPACT);
  private final JButton loadingDetails = Buttons.quiet("Details", Buttons.Height.COMPACT);
  private final PaneContent loadingBar =
      PaneContent.bar(
          new WrappingNoticeRow(
              progressText,
              Ui.row(StudioTheme.px("space-6"), cancelLoading, retryLoading, loadingDetails)));
  private LongSupplier announceClock = System::nanoTime;
  private String announced = "";
  private String pendingAnnouncement = "";
  private long announcedAt;
  private final Timer announceLater = new Timer(0, event -> announceNow(announceClock.getAsLong()));

  private final JLabel bannerText = Ui.small("", "text-secondary");
  private final JButton bannerAction = Buttons.quiet("", Buttons.Height.COMPACT);
  private final JButton bannerDetails = Buttons.quiet("Details", Buttons.Height.COMPACT);
  private final JButton dismissAssetHint =
      Buttons.quiet(Icons.get("close"), "Dismiss asset archive hint", Buttons.Height.COMPACT);
  private final JPanel bannerActions = new StudioPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
  private final JPanel banner = new BannerRow();
  private final PaneContent bannerBar = PaneContent.bar(banner);
  private @Nullable AssetCopy assetCopy;
  private @Nullable PreviewProgress bannerDiagnostic;
  private Runnable bannerCallback = () -> {};
  private @Nullable Runnable dismissAsset;
  private boolean assetHint;

  private final Prose saveText = Prose.small("", "text-secondary");
  private final JButton saveRetry = Buttons.link("Retry", Buttons.Height.COMPACT);
  private final JButton saveCancel = Buttons.link("Cancel", Buttons.Height.COMPACT);
  private final PaneContent saveBar =
      PaneContent.bar(new WrappingNoticeRow(saveText, Ui.row(0, saveRetry, saveCancel)));
  private @Nullable BooleanSupplier canRetryEdit;
  private @Nullable Runnable editRetry;

  private final Prose selectionText = Prose.small("", "text-secondary");
  private final JButton selectionAction =
      Buttons.link(Actions.get(SHOW_SELECTION).name(), Buttons.Height.COMPACT);
  private final PaneContent selectionBar =
      PaneContent.bar(new WrappingNoticeRow(selectionText, selectionAction, true));
  private @Nullable String selectionName;
  private String selectionMessage = "";
  private @Nullable SelectionNotice selectionOverride;

  private final Prose terrainText = Prose.small("", "text-secondary");
  private final JButton terrainAction = Buttons.link("", Buttons.Height.COMPACT);
  private final PaneContent terrainBar =
      PaneContent.bar(new WrappingNoticeRow(terrainText, terrainAction, true));
  private @Nullable TerrainNotice terrainNotice;

  private final Prose absenceText = Prose.small("", "text-secondary");
  private final PaneContent absenceBar =
      PaneContent.bar(new WrappingNoticeRow(absenceText, Ui.row(0)));

  private final Prose solveText = Prose.small("", "text-secondary");
  private final JButton solveAction = Buttons.link("Go to element", Buttons.Height.COMPACT);
  private final PaneContent solveBar =
      PaneContent.bar(new WrappingNoticeRow(solveText, Ui.row(0, solveAction)));
  private boolean hasSolveOwners;
  private final Runnable refreshSlot;

  /// @param refreshSlot lays the footer's slot out again from the whole view's state. The design
  ///   message, the selection override, the edit's save line and the solve owners run it once they
  ///   change, so whoever sets one need not.
  PreviewNotices(
      JComponent owner,
      SlicePane slices,
      BiConsumer<String, Runnable> dispatch,
      Runnable refreshSlot) {
    this.owner = owner;
    this.slices = slices;
    this.dispatch = dispatch;
    this.refreshSlot = refreshSlot;
    slot.setOpaque(false);
    slot.setVisible(false);
    FocusReturn.install(slot);
    address.setOpaque(false);
    progressText.setName("previewLoadingText");
    announceLater.setRepeats(false);
    mountBanner();
    mountSelection();
    mountSave();
    mountSolve();
  }

  private void mountBanner() {
    banner.setOpaque(false);
    bannerText.setName("previewBannerText");
    bannerText.putClientProperty("html.disable", true);
    bannerAction.setName("previewBannerAction");
    bannerAction.setVisible(false);
    bannerAction.addActionListener(event -> bannerCallback.run());
    dismissAssetHint.setToolTipText("Dismiss this hint for this site");
    dismissAssetHint.setName("previewDismissAssetHint");
    dismissAssetHint.putClientProperty("studio.actionId", "scene.dismiss-asset-hint");
    dismissAssetHint.setFocusable(true);
    dismissAssetHint.addActionListener(event -> {
      // The hint shows only after the way to dismiss it is given.
      Objects.requireNonNull(dismissAsset).run();
    });
    bannerDetails.setName("previewBannerDetails");
    bannerDetails.setVisible(false);
    bannerActions.setOpaque(false);
    int gap = StudioTheme.px("space-6");
    bannerActions.add(bannerAction);
    bannerActions.add(Box.createHorizontalStrut(gap));
    bannerActions.add(bannerDetails);
    bannerActions.add(Box.createHorizontalStrut(gap));
    bannerActions.add(dismissAssetHint);
    banner.add(bannerText, BorderLayout.CENTER);
    banner.add(bannerActions, BorderLayout.LINE_END);
  }

  private void mountSelection() {
    absenceText.setName("previewNoPlace");
    selectionText.setName("previewOutOfView");
    selectionText.setFocusable(false);
    selectionAction.setName("previewShowSelection");
    selectionAction.putClientProperty("studio.actionId", SHOW_SELECTION);
  }

  private void mountSolve() {
    solveText.setName("previewSolvingElements");
    solveAction.setName("previewGoToSolvingElement");
    bind(solveAction, "scene.go-to-solving-element", () -> {});
  }

  private void mountSave() {
    saveText.setName("previewSavingEdit");
    saveText.setFocusable(false);
    saveRetry.setName("previewRetryEdit");
    saveRetry.setActionCommand("scene.retry-edit");
    saveRetry.setVisible(false);
    saveCancel.setName("previewCancelSave");
    saveCancel.setActionCommand("design.cancel-save");
    saveCancel.setVisible(false);
    bind(saveCancel, "design.cancel-save", () -> {});
  }

  void bindActions(
      Runnable showSelection,
      Runnable retryEdit,
      Supplier<ViewMode> mode,
      Consumer<TerrainNotice> toggleBuried) {
    selectionAction.addActionListener(event -> {
      if (selectionBar.getParent() != slot) return;
      if (selectionOverride == null) dispatch.accept(SHOW_SELECTION, showSelection);
      else selectionOverride.invoke().run();
    });
    terrainText.setName("previewTerrainNotice");
    terrainAction.setName("previewToggleBuriedCells");
    terrainAction.putClientProperty("studio.actionId", TOGGLE_BURIED);
    terrainAction.addActionListener(event -> {
      if (terrainBar.getParent() == slot && terrainNotice != null)
        toggleBuried.accept(terrainNotice);
    });
    bind(saveRetry, "scene.retry-edit", retryEdit);
    bind(
        cancelLoading, PreviewLoading.CANCEL, () -> runProgress(mode.get(), PreviewLoading.CANCEL));
    bind(retryLoading, PreviewLoading.RETRY, () -> runProgress(mode.get(), PreviewLoading.RETRY));
    bind(
        loadingDetails,
        PreviewLoading.DETAILS,
        () -> runProgress(mode.get(), PreviewLoading.DETAILS));
    bind(
        bannerDetails,
        PreviewLoading.DETAILS,
        () -> runProgress(mode.get(), PreviewLoading.DETAILS));
  }

  private void bind(JButton button, String id, Runnable fallback) {
    button.putClientProperty("studio.actionId", id);
    button.addActionListener(event -> dispatch.accept(id, fallback));
  }

  JPanel slot() {
    return slot;
  }

  PreviewLoading loading() {
    return loading;
  }

  void designMessage(@Nullable JComponent message) {
    address.removeAll();
    if (message != null) address.add(message, BorderLayout.CENTER);
    designFinding = message != null && message.getClientProperty(View3dPane.FINDING_NOTICE) != null;
    slices.findingNotice(designFinding);
    address.revalidate();
    address.repaint();
    refreshSlot.run();
  }

  void solveOwners(List<String> owners) {
    hasSolveOwners = !owners.isEmpty();
    solveText.setText(SolveOwnerText.preview(owners));
    solveText.getAccessibleContext().setAccessibleName(solveText.getText());
    solveAction.setText(owners.size() > 1 ? "Go to element…" : "Go to element");
    refreshSlot.run();
  }

  void selection(@Nullable String name, String message) {
    if (Objects.equals(name, selectionName) && message.equals(selectionMessage)) return;
    selectionName = name;
    selectionMessage = message;
    if (selectionOverride == null) updateSelectionRow();
  }

  void selectionOverride(@Nullable SelectionNotice notice) {
    selectionOverride = notice;
    updateSelectionRow();
    refreshSlot.run();
  }

  /// Says why the selection has no place to show, or clears it with null. It carries no action:
  /// there is nothing to reveal until the engine knows where the element is.
  void absence(@Nullable String message) {
    String text = message == null ? "" : message;
    if (absenceText.getText().equals(text)) return;
    absenceText.setText(text);
    absenceText.getAccessibleContext().setAccessibleName(text);
    absenceBar.revalidate();
    absenceBar.repaint();
  }

  void terrainNotice(@Nullable TerrainNotice notice) {
    if (Objects.equals(terrainNotice, notice)) return;
    terrainNotice = notice;
    Buttons.cancelPress(terrainAction);
    if (notice == null) return;
    terrainText.setText(notice.message());
    terrainText.getAccessibleContext().setAccessibleName(notice.message());
    terrainAction.setText(notice.label());
    terrainBar.revalidate();
    terrainBar.repaint();
  }

  private void updateSelectionRow() {
    var notice = selectionOverride;
    var message = notice == null ? selectionMessage : notice.message();
    var id = notice == null ? SHOW_SELECTION : notice.actionId();
    var label = notice == null ? Actions.get(SHOW_SELECTION).name() : notice.label();
    // Keep focus on the button when its purpose changes. Cancel an in-progress press so its
    // release cannot activate a newly displayed action or a different selection.
    Buttons.cancelPress(selectionAction);
    selectionText.setText(message);
    selectionText.setToolTipText(message.isEmpty() ? null : message);
    selectionText.getAccessibleContext().setAccessibleName(message);
    selectionAction.putClientProperty("studio.actionId", id);
    selectionAction.setText(label);
    selectionBar.revalidate();
    selectionBar.repaint();
  }

  void editSave(
      @Nullable String message, @Nullable BooleanSupplier stillCurrent, @Nullable Runnable retry) {
    editRetry = retry;
    canRetryEdit = stillCurrent;
    saveCancel.setVisible(false);
    saveText.setText(message == null ? "" : message);
    saveText.getAccessibleContext().setAccessibleName(message);
    saveRetry.setVisible(retry != null);
    refreshSlot.run();
  }

  void saveCancel(boolean visible) {
    saveCancel.setVisible(visible);
    saveBar.revalidate();
  }

  boolean editRetryObsolete() {
    return canRetryEdit != null && !canRetryEdit.getAsBoolean();
  }

  @Nullable Runnable currentEditRetry() {
    // A retry comes with the check that says whether it still holds.
    return editRetry != null
            && Objects.requireNonNull(canRetryEdit).getAsBoolean()
            && saveBar.getParent() == slot
        ? editRetry
        : null;
  }

  void dismissAssetWith(Runnable dismiss) {
    dismissAsset = dismiss;
  }

  void assetHint(boolean visible) {
    dismissAssetHint.setVisible(visible);
    assetHint = visible;
  }

  void banner(
      @Nullable String text,
      @Nullable String label,
      @Nullable String id,
      Runnable callback,
      @Nullable String details) {
    assetHint = false;
    bannerCallback = callback;
    dismissAssetHint.setVisible(false);
    assetCopy =
        CHOOSE_ASSETS.equals(id) && text != null && label != null
            ? new AssetCopy(text, label)
            : null;
    bannerText.setText(text);
    bannerText.setToolTipText(text);
    bannerAction.setText(label);
    String accessibleAction = assetCopy == null ? null : assetCopy.action();
    bannerAction.getAccessibleContext().setAccessibleName(accessibleAction);
    bannerAction.setToolTipText(accessibleAction);
    bannerText
        .getAccessibleContext()
        .setAccessibleName(assetCopy == null ? null : assetCopy.status());
    bannerAction.putClientProperty("studio.actionId", id);
    bannerDiagnostic =
        details == null
            ? null
            // A notice with details has a message to head them.
            : new PreviewProgress(Objects.requireNonNull(text), 0, 0, details, null, null);
    bannerAction.setVisible(label != null);
    bannerDetails.setVisible(details != null);
    banner.setVisible(label != null || details != null);
  }

  private final class BannerRow extends StudioPanel {
    BannerRow() {
      super(new BorderLayout(StudioTheme.px("space-8"), 0));
    }

    @Override
    public void doLayout() {
      if (assetCopy != null) {
        if (assetHint) fitAssetCopy("No textures", "Add textures…");
        else if (bannerDiagnostic != null) fitAssetCopy("Archive error", "Choose…");
      }
      super.doLayout();
    }

    private void fitAssetCopy(String compactStatus, String compactAction) {
      // The row is fitted only while it shows an offer of assets.
      var copy = Objects.requireNonNull(assetCopy);
      // Measure the full copy and the other actions separately so the visible strings
      // cannot move the breakpoint.
      int otherActions =
          bannerActions.getPreferredSize().width - bannerAction.getPreferredSize().width;
      int fullWidth =
          otherActions
              + ((BorderLayout) getLayout()).getHgap()
              + textControlWidth(bannerText, copy.status())
              + textControlWidth(bannerAction, copy.action());
      boolean full = fullWidth <= getWidth();
      String status = full ? copy.status() : compactStatus;
      String action = full ? copy.action() : compactAction;
      if (!status.equals(bannerText.getText())) bannerText.setText(status);
      if (!action.equals(bannerAction.getText())) bannerAction.setText(action);
    }

    private static int textControlWidth(JComponent component, String text) {
      var font = component.getFontMetrics(component.getFont());
      var insets = component.getInsets();
      return SwingUtilities.computeStringWidth(font, text) + insets.left + insets.right;
    }
  }

  boolean bannerRuns(String id) {
    return id.equals(bannerAction.getClientProperty("studio.actionId"));
  }

  boolean canRetryOverlay(Context context) {
    return showBanner(context) && bannerRuns("scene.retry-overlay");
  }

  void retryOverlay(Context context) {
    if (canRetryOverlay(context)) bannerCallback.run();
  }

  void syncBanner(Context context) {
    bannerBar.setVisible(showBanner(context));
  }

  private boolean showBanner(Context context) {
    return !context.opening()
        && (bannerAction.isVisible() || bannerDetails.isVisible())
        && (!assetHint || context.mode() == ViewMode.SCENE || context.mode() == ViewMode.RENDER);
  }

  void refresh(Context context, Component readout) {
    var next = nextNotice(context);
    var previous = hasNotice() ? slot.getComponent(0) : null;
    if (next != previous) {
      slot.removeAll();
      // The terrain notice can be detached throughout a theme change.
      if (next == terrainBar) StudioTheme.refreshTree(terrainBar);
      if (next != null) slot.add(next, BorderLayout.CENTER);
      slot.setVisible(next != null);
      slot.revalidate();
      slot.repaint();
    }
    if (context.hasTools())
      readout.setVisible(
          (next == null || keepsReadout(context))
              && context.mode() != ViewMode.RENDER
              && !context.opening());
  }

  boolean hasNotice() {
    return slot.getComponentCount() != 0;
  }

  boolean showsWorldProgress() {
    return loading.hasWorldProgress() && loadingBar.getParent() == slot;
  }

  JButton cancelLoadingButton() {
    return cancelLoading;
  }

  JButton retryLoadingButton() {
    return retryLoading;
  }

  /// A standing report leaves the pointer readout available. Solve ownership and the asset hint can
  /// share the footer with path editing help.
  boolean keepsReadout(Context context) {
    if (context.pathEditHint()
        && (solveBar.getParent() == slot || assetHint && bannerBar.getParent() == slot))
      return true;
    if (loadingBar.getParent() != slot) return false;
    var display = loading.display(context.mode());
    return display != null && display.standing();
  }

  private @Nullable Component nextNotice(Context context) {
    // Fixing the source can unblock the design even while the world is loading.
    if (designFinding) return address;
    if (!saveText.getText().isEmpty()) return saveBar;
    if (loading.display(context.mode()) != null) return loadingBar;
    if (address.getComponentCount() != 0) return address;
    // A gesture that just ended takes the readout over hints and selection notices.
    if (context.readoutLeads()) return null;
    var review = context.sliced() ? slices.reviewNotice() : null;
    if (review != null) return review;
    var selection = selectionNotice(context);
    if (selection != null) return selection;
    return secondaryNotice(context);
  }

  private @Nullable Component secondaryNotice(Context context) {
    if (showSolveOwner(context)) return solveBar;
    if (!absenceText.getText().isEmpty()) return absenceBar;
    boolean bannerShown = showBanner(context);
    if (terrainNotice != null && (!bannerShown || assetHint)) return terrainBar;
    if (bannerShown) return bannerBar;
    return context.hasTools() && !context.gripReadout() && context.sliced()
        ? slices.sliceNotice()
        : null;
  }

  private @Nullable Component selectionNotice(Context context) {
    if (selectionOverride != null) return selectionBar;
    if (selectionName == null) return null;
    // With only declarations to draw, the selected outline's cut is the useful destination.
    if (context.sliced()
        && !slices.selectionUsesOutlineOnly()
        && slices.selectionOutsideSlice(selectionName) != null) {
      // An outline can be outside the cut even when its cells come from another element.
      if (showSolveOwner(context)) return solveBar;
      var recovery = context.hasTools() ? slices.sliceRecoveryNotice() : null;
      if (recovery != null) return recovery;
    }
    return selectionBar;
  }

  private boolean showSolveOwner(Context context) {
    var design = context.design();
    return hasSolveOwners
        && !context.drawing()
        && design != null
        && design.engine() == DesignState.Engine.READY
        && !design.refusesSolve()
        && !design.reviewOpen()
        && !slices.isPlanShowing()
        && (context.sliced() || context.mode() == ViewMode.SCENE);
  }

  void refreshProgress(ViewMode mode) {
    var display = loading.display(mode);
    if (display == null) return;
    var progress = display.progress();
    progressText.setText(progress.message());
    announce(progress);
    cancelLoading.setVisible(progress.stop() != null);
    retryLoading.setVisible(progress.retry() != null);
    loadingDetails.setVisible(progress.details() != null);
    loadingBar.revalidate();
  }

  /// The visible percentage always updates. Assistive technology hears changes in kind immediately
  /// and percentage changes at most once every ten seconds.
  private void announce(PreviewProgress progress) {
    long now = announceClock.getAsLong();
    progressText.getAccessibleContext().setAccessibleDescription(tileCount(progress));
    pendingAnnouncement = progress.message();
    boolean kindChanged = !withoutPercent(pendingAnnouncement).equals(withoutPercent(announced));
    if (kindChanged || now - announcedAt >= ANNOUNCE_INTERVAL_NANOS) {
      announceNow(now);
    } else if (!announceLater.isRunning()) {
      long wait = ANNOUNCE_INTERVAL_NANOS - (now - announcedAt);
      announceLater.setInitialDelay((int) TimeUnit.NANOSECONDS.toMillis(wait) + 1);
      announceLater.restart();
    }
  }

  private void announceNow(long now) {
    announceLater.stop();
    announced = pendingAnnouncement;
    announcedAt = now;
    progressText.getAccessibleContext().setAccessibleName(announced);
  }

  private static String withoutPercent(String sentence) {
    return sentence.replaceAll(": \\d+%$", "");
  }

  void useAnnouncementClock(LongSupplier clock) {
    announceClock = clock;
  }

  void close() {
    announceLater.stop();
  }

  @Nullable String progressDetails(ViewMode mode) {
    var display = loading.display(mode);
    return display == null ? null : display.progress().details();
  }

  @Nullable String progressUnavailable(ViewMode mode, String id) {
    return PreviewLoading.unavailable(id, progressForAction(mode, id));
  }

  private @Nullable PreviewProgress progressForAction(ViewMode mode, String id) {
    return loading.forAction(mode, id, bannerBar.getParent() == slot ? bannerDiagnostic : null);
  }

  void runProgress(ViewMode mode, String id) {
    var progress = progressForAction(mode, id);
    if (PreviewLoading.unavailable(id, progress) != null) return;
    // Without a task, or without what the action needs, the check above has returned.
    var task = Objects.requireNonNull(progress);
    switch (id) {
      case PreviewLoading.CANCEL -> Objects.requireNonNull(task.stop()).run();
      case PreviewLoading.RETRY -> Objects.requireNonNull(task.retry()).run();
      case PreviewLoading.DETAILS ->
          showDetails(
              "Preview details",
              task.message(),
              Objects.requireNonNull(task.details()),
              tileCount(task));
      default -> throw new IllegalArgumentException(id);
    }
  }

  void showDetails(String title, String headline, String diagnostic, String status) {
    var dialog =
        new DialogScaffold(DialogScaffold.Width.WIDE, DialogScaffold.Risk.ORDINARY)
            .heading(headline);
    var output = new JTextArea(diagnostic, 8, 1);
    output.setEditable(false);
    output.setFont(StudioTheme.font("code"));
    output.getAccessibleContext().setAccessibleName("Exact output");
    var copy = Buttons.secondary("Copy");
    copy.putClientProperty("studio.actionId", "edit.copy");
    copy.addActionListener(event -> {
      output.selectAll();
      output.copy();
    });
    var detail = new JScrollPane(output);
    if (!status.isEmpty())
      dialog.body(Ui.column(StudioTheme.px("space-6"), Ui.small(status, "text-secondary"), detail));
    else dialog.body(detail);
    dialog.secondary(copy).showModal(owner, title);
  }

  private static String tileCount(PreviewProgress progress) {
    return progress.total() > 0 ? progress.completed() + " of " + progress.total() + " tiles" : "";
  }
}
