package org.assemblyengine.studio.tools;

import com.formdev.flatlaf.FlatClientProperties;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Point;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.AbstractAction;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import javax.swing.UIManager;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.StudioAction;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.ui.WrapRow;
import org.assemblyengine.studio.ui.kit.NumberField;
import org.jspecify.annotations.Nullable;

/// The instructions belong to the drawing, not to the workspace status line. Wrap them when the
/// preview shares a narrow dock with the editor.
public final class DrawingPrompt extends StudioPanel {
  private final JTextArea step = line("ui-title", "text-primary");
  private final JTextArea instruction = line("ui-small", "text-primary");
  private final JTextArea keys = line("ui-caption", "text-muted");
  private final JTextArea error = line("ui-small", "danger-text");
  private final JPanel copy = new StudioPanel();
  private final JPanel summary = new StudioPanel();
  private final JPanel trailing = new StudioPanel(new BorderLayout());
  private final JButton changeHeight = Buttons.secondary("Change height", Buttons.Height.COMPACT);
  private final JPanel footer =
      new StudioPanel(new BorderLayout(StudioTheme.px("space-8"), StudioTheme.px("space-4")));
  private final JPanel footerActions =
      new StudioPanel(new BorderLayout(StudioTheme.px("space-8"), StudioTheme.px("space-4")));
  private final JPanel buttons = new StudioPanel(new GridBagLayout());
  private final JPanel actions =
      new StudioPanel(
          new java.awt.FlowLayout(java.awt.FlowLayout.LEADING, StudioTheme.px("space-8"), 0));
  private final WrapRow compactBand = new WrapRow(StudioTheme.px("space-16"));
  private final JPanel recovery = new StudioPanel();
  private final JButton nextStep = Buttons.secondary("", Buttons.Height.COMPACT);
  private final JButton details = Buttons.quiet("Details", Buttons.Height.COMPACT);
  private final JButton dismiss = Buttons.quiet("Dismiss", Buttons.Height.COMPACT);
  private ToolSession.@Nullable Notice externalNotice;
  private final JButton finish = Buttons.primary("", Buttons.Height.COMPACT);
  private final JButton back = Buttons.quiet("Back", Buttons.Height.COMPACT);
  private final JButton cancel = Buttons.quiet("Cancel", Buttons.Height.COMPACT);
  private final NumberField measurementField = new NumberField("Width in blocks", 1, "blocks");
  private final JLabel measurementLabel = Ui.small("Width", "text-muted");
  private final JPanel measurementControl =
      new StudioPanel(new BorderLayout(StudioTheme.px("space-4"), 0));
  private final JLabel backWhy = Ui.small("", "text-muted");
  private final JTextArea finishWhy = line("ui-caption", "text-muted");
  // In the compact strip each key sits beside the button it presses, not in a column of its own.
  private final JLabel cancelKey = Ui.caption("Esc", "text-muted");
  private final JLabel finishKey = Ui.caption("Enter", "text-muted");
  // The other way to give a tool that takes points what it needs. Its name and key are the
  // action's.
  private final StudioAction pickAction;
  private final JButton pickStart;
  private final JLabel pickKey;
  private final JLabel stage = new JLabel();
  private final JTextArea compactTitle = line("ui-title", "text-primary");
  private final JPanel heading = new StudioPanel();
  private static final String PICK_LEVEL =
      "Click ground, or switch to Side to pick an exact height";
  private static final String CHECKING_LEVELS = "Checking reachable levels…";
  private static final String WRITES_DESIGN = "Writes to this design file.";
  private static final String MEASUREMENT_KEYS = "Enter accepts · Esc clears";
  private boolean compact;
  private boolean defaultLevel;
  private boolean drawing;
  private @Nullable Point drawingPointer;
  private @Nullable String workerResult;
  private String workerGuidance = "";
  private @Nullable Function<String, @Nullable String> refusal;
  private @Nullable String title;
  private boolean standaloneLevelPick;
  private boolean noPickCandidates;
  private @Nullable JComponent pickEditor;
  private @Nullable StationGesture stations;
  private @Nullable JComponent coordinateField;
  private MeasurementModel.State measurementState =
      new MeasurementModel.State(false, MeasurementModel.Dimension.NONE, "", 0, null, null);
  private Consumer<String> measurementEdit = text -> {};

  public DrawingPrompt() {
    this(Actions.get("tools.pick"));
  }

  DrawingPrompt(StudioAction pickAction) {
    super(new BorderLayout(StudioTheme.px("space-8"), StudioTheme.px("space-4")));
    this.pickAction = pickAction;
    pickStart = Buttons.secondary(pickAction.name(), Buttons.Height.COMPACT);
    pickKey = Ui.caption(pickAction.keyText(), "text-muted");
    StudioTheme.bg(this, "surface-panel");
    int x = StudioTheme.px("space-12"), y = StudioTheme.px("space-8");
    setBorder(
        javax.swing.BorderFactory.createCompoundBorder(
            Ui.line(StudioTheme.px("stroke-hairline"), 0, 0, 0), Ui.pad(y, x, y, x)));
    initializeSummary();
    trailing.setOpaque(false);
    changeHeight.setVisible(false);
    changeHeight.setToolTipText("Change height (H)");
    changeHeight.setActionCommand("inspector.changeHeight");
    changeHeight.putClientProperty("studio.actionId", "inspector.changeHeight");
    trailing.add(changeHeight, BorderLayout.NORTH);
    add(trailing, BorderLayout.EAST);
    initializeFooter();
    setVisible(false);
    FocusReturn.install(this);
  }

  private void initializeSummary() {
    copy.setOpaque(false);
    copy.setLayout(new BorderLayout(StudioTheme.px("space-8"), 0));
    summary.setOpaque(false);
    summary.setLayout(new GridBagLayout());
    heading.setOpaque(false);
    heading.setVisible(false);
    stage.setFont(StudioTheme.font("ui-caption"));
    StudioTheme.fg(stage, "text-muted");
    stage.setHorizontalAlignment(javax.swing.SwingConstants.LEADING);
    compactTitle.setName("drawingStepTitle");
    compactTitle.setFont(StudioTheme.font("ui-title"));
    StudioTheme.fg(compactTitle, "text-primary");
    heading.setLayout(new BorderLayout());
    heading.add(stage, BorderLayout.NORTH);
    heading.add(compactTitle, BorderLayout.CENTER);
    step.setVisible(true);
    instruction.setVisible(false);
    keys.setLineWrap(false);
    error.setVisible(false);
    var summaryRows = List.of(heading, step, instruction, error);
    for (int rowIndex = 0; rowIndex < summaryRows.size(); rowIndex++) {
      var constraints = new GridBagConstraints();
      constraints.gridx = 0;
      constraints.gridy = rowIndex;
      constraints.weightx = 1;
      constraints.fill = GridBagConstraints.HORIZONTAL;
      constraints.anchor = GridBagConstraints.NORTHWEST;
      summary.add(summaryRows.get(rowIndex), constraints);
    }
    copy.add(summary, BorderLayout.CENTER);
    copy.add(keys, BorderLayout.LINE_END);
    add(copy, BorderLayout.CENTER);
  }

  private void initializeFooter() {
    footer.setOpaque(false);
    footerActions.setOpaque(false);
    actions.setOpaque(false);
    recovery.setOpaque(false);
    recovery.setLayout(
        new java.awt.FlowLayout(java.awt.FlowLayout.TRAILING, StudioTheme.px("space-2"), 0));
    recovery.add(nextStep);
    recovery.add(details);
    recovery.add(dismiss);
    recovery.setVisible(false);
    footer.add(recovery, BorderLayout.SOUTH);
    buttons.setOpaque(false);
    var buttonGap = new GridBagConstraints();
    buttonGap.insets.left = StudioTheme.px("space-8");
    backWhy.setFont(StudioTheme.font("ui-caption"));
    finishWhy.setFont(StudioTheme.font("ui-caption"));
    backWhy.setVisible(false);
    finishWhy.setVisible(false);
    measurementField.commitOnFocusLost(false);
    measurementField.selectOnFocus(true);
    measurementField.setVisible(false);
    measurementLabel.setFont(StudioTheme.font("ui-caption"));
    measurementControl.setOpaque(false);
    measurementControl.setPreferredSize(
        new Dimension(
            StudioTheme.px("inspector-label-max-width") - StudioTheme.px("space-24"),
            StudioTheme.px("control-height-compact")));
    measurementControl.add(measurementLabel, BorderLayout.LINE_START);
    measurementControl.add(measurementField, BorderLayout.CENTER);
    measurementControl.setVisible(false);
    footerActions.add(measurementControl, BorderLayout.NORTH);
    initializePick();
    buttons.add(back);
    buttons.add(backWhy, buttonGap);
    buttons.add(cancel, buttonGap);
    cancelKey.setName("drawingCancelKey");
    cancelKey.setVisible(false);
    buttons.add(cancelKey, buttonGap);
    finish.setName("drawingFinish");
    buttons.add(finishWhy, buttonGap);
    buttons.add(finish, buttonGap);
    finishKey.setName("drawingFinishKey");
    finishKey.setVisible(false);
    buttons.add(finishKey, buttonGap);
    footerActions.add(buttons, BorderLayout.LINE_END);
    footer.add(footerActions, BorderLayout.CENTER);
    add(footer, BorderLayout.SOUTH);
  }

  public NumberField measurementField() {
    return measurementField;
  }

  public void onMeasurementEdit(Consumer<String> listener) {
    measurementEdit = listener;
    measurementField.onEdit(() -> measurementEdit.accept(measurementField.input().getText()));
  }

  public void measurement(MeasurementModel.State state, boolean busy) {
    measurementState = state;
    measurementControl.setVisible(state.visible());
    measurementField.setVisible(state.visible());
    if (state.visible()) {
      measurementLabel.setText(state.label());
      measurementField
          .input()
          .getAccessibleContext()
          .setAccessibleName(state.label() + " in blocks");
      if (state.typedText() == null) measurementField.setDraftValue(state.value());
      else measurementField.setDraftText(state.typedText());
      measurementField.setUnit(state.unit());
      measurementField.setDraftInvalidMessage(state.error());
      measurementField.setDisabledReason(busy ? "Wait for the tool operation to finish." : null);
      // The compact strip shows only the button keys, so the field carries its own.
      measurementField.setGuidance(MEASUREMENT_KEYS);
    }
    revalidate();
    repaint();
  }

  private static JTextArea line(String font, String ink) {
    var area = new JTextArea();
    area.setFont(StudioTheme.font(font));
    StudioTheme.fg(area, ink);
    area.setOpaque(false);
    // A null border is the look and feel's to fill, so a theme change would pad the text.
    area.setBorder(javax.swing.BorderFactory.createEmptyBorder());
    area.setLineWrap(true);
    area.setWrapStyleWord(true);
    area.setFocusable(false);
    area.setEditable(false);
    return area;
  }

  public void throughPointer(@Nullable Point next) {
    if (next != null && (!drawing || !super.contains(next.x, next.y) || contains(next.x, next.y)))
      next = null;
    if (Objects.equals(drawingPointer, next)) return;
    drawingPointer = next;
    repaint();
  }

  @Override
  protected void paintChildren(Graphics g) {
    super.paintChildren(g);
    if (drawingPointer == null) return;
    var mark = (Graphics2D) g.create();
    mark.setColor(StudioTheme.color("cad-snap"));
    mark.setStroke(new BasicStroke(StudioTheme.px("stroke-selection")));
    int radius = StudioTheme.px("space-4");
    int x = drawingPointer.x, y = drawingPointer.y;
    mark.drawLine(x - radius, y, x + radius, y);
    mark.drawLine(x, y - radius, x, y + radius);
    mark.dispose();
  }

  public void coordinates(JComponent field) {
    if (pickEditor == null && coordinateField != null) footer.remove(coordinateField);
    coordinateField = field;
    if (pickEditor == null) footer.add(field, BorderLayout.NORTH);
  }

  public void picking(@Nullable JComponent editor) {
    if (pickEditor == editor) return;
    var previous = activeEditor();
    if (previous != null) footer.remove(previous);
    pickEditor = editor;
    var current = activeEditor();
    if (current != null) footer.add(current, BorderLayout.NORTH);
  }

  private @Nullable JComponent activeEditor() {
    return pickEditor == null ? coordinateField : pickEditor;
  }

  private void sizeEditor(int width) {
    var editor = activeEditor();
    // The editor needs its allocated width before the footer asks how tall its text will be.
    if (editor != null && editor.isVisible()) editor.setSize(width, editor.getHeight());
  }

  /// The station pointing whose steps the prompt shows while it runs.
  public void stations(StationGesture gesture) {
    stations = gesture;
  }

  public void title(String value) {
    title = value;
  }

  public void workerResult(@Nullable String label) {
    workerResult = label;
  }

  public void workerGuidance(String guidance) {
    workerGuidance = guidance;
  }

  public void commands(
      Function<String, @Nullable String> unavailable, java.util.function.Consumer<String> run) {
    refusal = unavailable;
    bind(finish, "tools.commit", run);
    bind(pickStart, "tools.pick", run);
    bind(back, "tools.draw-remove", run);
    bind(cancel, "tools.cancel", run);
    bind(nextStep, "tools.retry-drawing", run);
    bind(details, "tools.notice-details", run);
    bind(dismiss, "tools.dismiss-notice", run);
    var keys = getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT);
    keys.put(KeyStroke.getKeyStroke("ENTER"), "finish");
    keys.put(KeyStroke.getKeyStroke("BACK_SPACE"), "back");
    keys.put(KeyStroke.getKeyStroke("ESCAPE"), "cancel");
    keys.put(KeyStroke.getKeyStroke("H"), "changeHeight");
    getActionMap()
        .put(
            "finish",
            new AbstractAction() {
              @Override
              public void actionPerformed(java.awt.event.ActionEvent event) {
                // Return previews the selection while the pick is open, sets a station while one is
                // pointed at, and at the element step does not finish, as it does in the view.
                if (pickEditor != null || stations == null) click(finish).actionPerformed(event);
                else if (stations.pointing()) stations.set();
                else if (stations.phase() != StationGesture.Phase.ELEMENT)
                  click(finish).actionPerformed(event);
              }
            });
    getActionMap().put("back", click(back));
    getActionMap().put("changeHeight", click(changeHeight));
    getActionMap()
        .put(
            "cancel",
            new AbstractAction() {
              @Override
              public void actionPerformed(java.awt.event.ActionEvent event) {
                boolean canCancel = cancel.isVisible() && unavailable(cancel) == null;
                // Escape closes an open pick first. While stations are pointed at, it walks back a
                // step, as it does in the view.
                if (pickEditor != null) click(cancel).actionPerformed(event);
                else if (stations != null && stations.pointing())
                  click(back).actionPerformed(event);
                else if (drawing && canCancel) cancel.doClick(0);
                else if (dismiss.isVisible() && dismiss.isEnabled()) dismiss.doClick(0);
                else if (canCancel) cancel.doClick(0);
              }
            });
  }

  private void initializePick() {
    pickStart.setName("drawingPick");
    pickKey.setName("drawingPickKey");
    showPick(false);
    buttons.add(pickStart);
    buttons.add(pickKey);
  }

  /// Offers picking exactly while the action would start it and nothing is picked yet, so the
  /// prompt and the action can't disagree.
  private void offerPick(ToolSession session) {
    buttonState(pickStart, "tools.pick", pickAction.keyText(), session.unavailableReason("pick"));
    showPick(
        session.takesEitherForm()
            && session.picks().stream().allMatch(pick -> pick.elements().isEmpty())
            && unavailable(pickStart) == null);
  }

  private void showPick(boolean shown) {
    pickStart.setVisible(shown);
    pickKey.setVisible(shown && !pickKey.getText().isEmpty());
  }

  private static void bind(JButton button, String id, java.util.function.Consumer<String> run) {
    button.setActionCommand(id);
    button.putClientProperty("studio.actionId", id);
    button.addActionListener(event -> {
      if (unavailable(button) == null) run.accept(event.getActionCommand());
    });
  }

  private static @Nullable String unavailable(JButton button) {
    return button.getClientProperty("studio.unavailableReason") instanceof String reason
        ? reason
        : null;
  }

  private static AbstractAction click(JButton button) {
    return new AbstractAction() {
      @Override
      public void actionPerformed(java.awt.event.ActionEvent event) {
        if (button.isVisible() && button.isEnabled() && unavailable(button) == null)
          button.doClick(0);
      }
    };
  }

  public void finish() {
    if (isVisible()
        && buttons.isVisible()
        && finish.isVisible()
        && finish.isEnabled()
        && unavailable(finish) == null) finish.doClick(0);
  }

  public @Nullable String finishLabel() {
    return isVisible() && buttons.isVisible() && finish.isVisible() && pickEditor == null
        ? finish.getText()
        : null;
  }

  public String guidance() {
    if (!isVisible()) return "";
    String stageName = compact ? compactTitle.getText() : step.getText();
    if (compact && stage.isVisible()) stageName = stage.getText() + " · " + stageName;
    return join(
        stageName,
        error.isVisible() ? error.getText() : instruction.isVisible() ? instruction.getText() : "");
  }

  private void controls(ToolSession session, boolean offerHeight, boolean pickLevel) {
    boolean active = session.placement() != null || session.tool() != null;
    footer.setVisible(active && !offerHeight);
    buttons.setVisible(active && !offerHeight);
    if (!active || offerHeight) return;
    cancel.setVisible(true);
    finish.setVisible(!pickLevel);
    back.setVisible(!pickLevel && session.needsDrawing());
    backWhy.setVisible(false);
    finishWhy.setVisible(false);
    if (!pickLevel) {
      finishButton(session, refusal == null ? session.finishRefusal() : null);
      String unavailable = unavailable(finish);
      showReason(
          finishWhy,
          unavailable == null || unavailable.equals(measurementState.error()) ? null : unavailable,
          "");
      if (session.writesDesign())
        finish.setToolTipText(finish.getToolTipText() + " " + WRITES_DESIGN);
      finish.getAccessibleContext().setAccessibleDescription(finish.getToolTipText());
      buttonState(back, "tools.draw-remove", "Backspace", session.backReason());
      if (!session.drawing().isEmpty()) showReason(backWhy, unavailable(back), "");
    }
    buttonState(cancel, "tools.cancel", "Esc", session.unavailableReason("cancel"));
    offerPick(session);
  }

  private void finishButton(ToolSession session, @Nullable String reason) {
    String label = finishLabel(session);
    finish.setVisible(true);
    finish.putClientProperty("studio.fullLabel", label);
    if (!label.equals(finish.getText())) finish.setText(label);
    buttonState(finish, "tools.commit", "Enter", reason);
  }

  private String finishLabel(ToolSession session) {
    var draft = session.hostDraft();
    String label =
        draft != null
            ? draft.finishLabel()
            : workerResult == null || workerResult.isBlank()
                ? session.writesDesign() ? "Save edit" : "Keep drawing"
                : workerResult;
    if (session.footprintLevelStep()
        && (!measurementState.visible()
            || measurementState.dimension() == MeasurementModel.Dimension.LEVEL)
        // A pending input is accepted separately, and a refused drawing cannot submit its level.
        && !measurementState.typing()
        && session.finishRefusal() == null) {
      var level = session.footprintLevelText();
      if (level != null)
        label +=
            " at level "
                + level
                + (defaultLevel
                    ? " (default)"
                    : session.usesGroundFootprintLevel() ? " (ground)" : "");
    }
    return label;
  }

  private void showReason(JLabel label, @Nullable String reason, String prefix) {
    label.setText(reason == null ? "" : prefix + reason);
    label.setToolTipText(reason);
    label.setVisible(reason != null);
  }

  private void showReason(JTextArea area, @Nullable String reason, String prefix) {
    area.setText(reason == null ? "" : prefix + reason);
    area.setToolTipText(reason);
    area.setVisible(reason != null);
  }

  private void placeFooter(boolean inline) {
    String constraint = inline ? BorderLayout.LINE_END : BorderLayout.SOUTH;
    var layout = (BorderLayout) getLayout();
    if (footer.getParent() == this && constraint.equals(layout.getConstraints(footer))) return;
    Container parent = footer.getParent();
    if (parent != null) parent.remove(footer);
    add(footer, constraint);
  }

  private void placeMeasurement(boolean shared) {
    var layout = (BorderLayout) footerActions.getLayout();
    String constraint = shared ? BorderLayout.LINE_START : BorderLayout.NORTH;
    if (measurementControl.getParent() == footerActions
        && constraint.equals(layout.getConstraints(measurementControl))) return;
    Container parent = measurementControl.getParent();
    if (parent != null) parent.remove(measurementControl);
    footerActions.add(measurementControl, constraint);
  }

  private void arrangeCompactActions(boolean stacked) {
    boolean configured =
        measurementControl.getParent() == actions
            && buttons.getParent() == actions
            && (stacked
                ? actions.getLayout() instanceof BoxLayout
                : actions.getLayout() instanceof java.awt.FlowLayout);
    if (configured) return;
    actions.removeAll();
    if (stacked) {
      actions.setLayout(new BoxLayout(actions, BoxLayout.Y_AXIS));
      measurementControl.setAlignmentX(java.awt.Component.LEFT_ALIGNMENT);
      buttons.setAlignmentX(java.awt.Component.LEFT_ALIGNMENT);
    } else {
      actions.setLayout(
          new java.awt.FlowLayout(java.awt.FlowLayout.LEADING, StudioTheme.px("space-8"), 0));
    }
    actions.add(measurementControl);
    actions.add(buttons);
  }

  private @Nullable String unavailableReason(String id, @Nullable String fallback) {
    return refusal == null ? fallback : refusal.apply(id);
  }

  private void buttonState(JButton button, String id, String key, @Nullable String reason) {
    button.setActionCommand(id);
    button.putClientProperty("studio.actionId", id);
    String unavailable = unavailableReason(id, reason);
    button.putClientProperty("studio.unavailableReason", unavailable);
    button.setFocusable(true);
    Buttons.block(button, unavailable);
    button.putClientProperty(
        FlatClientProperties.STYLE_CLASS,
        button != finish ? null : unavailable == null ? "primary" : "secondary");
    StudioTheme.fg(button, unavailable == null && button == finish ? "on-accent" : "text-primary");
    // A command can be bound to no key.
    String shortcut = key.isEmpty() ? "" : " (" + key + ")";
    button.setToolTipText(
        button.getText() + shortcut + (unavailable == null ? "" : ". " + unavailable));
    button.getAccessibleContext().setAccessibleDescription(button.getToolTipText());
  }

  public void pointerLevel(@Nullable Long level) {
    if (!standaloneLevelPick) return;
    getAccessibleContext()
        .setAccessibleDescription(
            (error.isVisible() ? error.getText() + " " : "")
                + instruction.getText()
                + (level == null ? ". Esc cancels." : ". Y " + level + ". Esc cancels."));
  }

  public void externalNotice(ToolSession.@Nullable Notice next) {
    externalNotice = next;
  }

  private static @Nullable String noticeLabel(ToolSession.@Nullable Notice notice) {
    if (notice == null) return null;
    return notice.actionLabel() != null ? notice.actionLabel() : noticeLabel(notice.actionId());
  }

  private static @Nullable String noticeLabel(@Nullable String action) {
    return switch (action == null ? "" : action) {
      case "tools.retry-drawing", "tools.retry-list" -> "Retry";
      case "tools.coordinates" -> "Move tool point with coordinates…";
      case "tools.open-design-file" -> "Open design file";
      case "tools.range" -> "Edit range…";
      case "tools.cancel-job" -> "Cancel tool job";
      case "go.element" -> "Go to element…";
      default -> null;
    };
  }

  private @Nullable String unavailable(@Nullable String action) {
    return action == null || refusal == null ? null : refusal.apply(action);
  }

  private void noticeControls(ToolSession session, ToolSession.@Nullable Notice notice) {
    String action = notice == null ? null : notice.actionId();
    String label = noticeLabel(notice);
    String reason = label == null ? null : unavailable(action);
    nextStep.setVisible(label != null && reason == null);
    if (nextStep.isVisible()) {
      nextStep.setActionCommand(action);
      nextStep.putClientProperty("studio.actionId", action);
      nextStep.setText(label);
    }
    details.setVisible(
        notice != null && notice.details() != null && unavailable("tools.notice-details") == null);
    dismiss.setVisible(session.canDismissError() || session.hasRedrawHeightOffer());
    // A hidden control keeps its last label; only the ones that show belong in the tree, so a
    // finished job's "Cancel tool job" is not announced beside the prompt's own Cancel.
    recovery.removeAll();
    for (var button : List.of(nextStep, details, dismiss))
      if (button.isVisible()) recovery.add(button);
    recovery.revalidate();
    recovery.setVisible(nextStep.isVisible() || details.isVisible() || dismiss.isVisible());
    footer.setVisible(footer.isVisible() || recovery.isVisible());
  }

  private void compact(boolean next) {
    if (compact == next) return;
    compact = next;
    // The editor keeps its footer row when the measurement and drawing buttons move.
    footerActions.setVisible(!next);
    var layout = (BorderLayout) getLayout();
    if (next) {
      copy.remove(summary);
      copy.remove(keys);
      footerActions.remove(measurementControl);
      footerActions.remove(buttons);
      actions.add(measurementControl);
      actions.add(buttons);
      compactBand.add(summary);
      compactBand.add(actions);
      remove(copy);
      remove(trailing);
      add(compactBand, BorderLayout.CENTER);
    } else {
      compactBand.remove(summary);
      compactBand.remove(actions);
      actions.remove(measurementControl);
      actions.remove(buttons);
      copy.add(summary, BorderLayout.CENTER);
      copy.add(keys, BorderLayout.LINE_END);
      footerActions.add(measurementControl, BorderLayout.NORTH);
      footerActions.add(buttons, BorderLayout.LINE_END);
      remove(compactBand);
      add(copy, BorderLayout.CENTER);
      add(trailing, BorderLayout.EAST);
    }
    layout.setHgap(StudioTheme.px(next ? "space-2" : "space-8"));
    int vertical = StudioTheme.px(next ? "space-6" : "space-8");
    int right = StudioTheme.px(next ? "space-8" : "space-12");
    int left = StudioTheme.px("space-12");
    setBorder(
        javax.swing.BorderFactory.createCompoundBorder(
            Ui.line(StudioTheme.px("stroke-hairline"), 0, 0, 0),
            Ui.pad(vertical, right, vertical, left)));
    int side = next ? 0 : StudioTheme.px("space-6");
    back.setMargin(new Insets(0, side, 0, side));
    cancel.setMargin(new Insets(0, side, 0, side));
    var quietFont = next ? StudioTheme.font("ui-caption") : UIManager.getFont("Button.font");
    back.setFont(quietFont);
    cancel.setFont(quietFont);
    var actionFont = next ? StudioTheme.font("ui-small") : UIManager.getFont("Button.font");
    finish.setFont(actionFont);
    pickStart.setFont(actionFont);
    heading.setVisible(next);
    step.setVisible(!next);
    revalidate();
  }

  public void onChangeHeight(Runnable run) {
    changeHeight.addActionListener(event -> run.run());
  }

  public void update(ToolSession session, boolean appendingPoints, boolean side) {
    var notice = session.notice() == null ? externalNotice : session.notice();
    drawing = session.needsDrawing() && pickEditor == null;
    if (!drawing) throughPointer(null);
    instruction.setVisible(false);
    standaloneLevelPick = false;
    noPickCandidates = session.noPickCandidates();
    if (tookPrompt(session, notice)) return;
    var placement = neededPlacement(session);
    var draft = session.hostDraft();
    boolean pickLevel = draft != null && draft.pickLevel();
    boolean offerHeight = session.hasRedrawHeightOffer();
    compact(placement != null);
    defaultLevel = session.footprintLevelStep() && session.usesDefaultFootprintLevel();
    setVisible(promptVisible(session, notice, placement, offerHeight));
    // LINE_END holds the active commands; EAST is used only after a redraw.
    changeHeight.setVisible(offerHeight);
    trailing.setVisible(offerHeight);
    controls(session, offerHeight, pickLevel);
    noticeControls(session, notice);
    if (!isVisible()) return;
    if (offerHeight) {
      copy(
          "Footprint redrawn",
          session.redrawHeightFacts() + " kept\nChange height (H) · Dismiss (Esc)",
          null);
      return;
    }
    if (noticeOnly(session, notice, placement)) {
      copy(
          Objects.requireNonNull(notice).text(),
          dismiss.isVisible() ? "Esc dismisses the notice" : "",
          null);
      return;
    }
    String title = name(session);
    String progress = session.drawingProgress(title);
    if (progress != null && !pickLevel) {
      compact(false);
      finish.setVisible(false);
      back.setVisible(false);
      cancel.setVisible(session.unavailableReason("cancel") == null);
      copy(progress, join(workerGuidance(session), cancel.isVisible() ? "Esc cancels" : ""), null);
      return;
    }
    if (placement instanceof ToolClient.Box) {
      updateBox(session, side);
      return;
    }
    updateSequence(session, appendingPoints, side, notice, placement, draft, pickLevel, title);
  }

  /// The drawing the prompt walks through. Without the need for one it reads as the prompt of a
  /// tool that takes no points.
  private static ToolClient.@Nullable Placement neededPlacement(ToolSession session) {
    return session.needsDrawing() ? session.placement() : null;
  }

  private static boolean noticeOnly(
      ToolSession session,
      ToolSession.@Nullable Notice notice,
      ToolClient.@Nullable Placement placement) {
    return notice != null && placement == null && session.tool() == null;
  }

  private boolean promptVisible(
      ToolSession session,
      ToolSession.@Nullable Notice notice,
      ToolClient.@Nullable Placement placement,
      boolean offerHeight) {
    return placement != null
        || session.tool() != null
        || session.drawingError() != null
        || notice != null
        || offerHeight;
  }

  private void updateSequence(
      ToolSession session,
      boolean appendingPoints,
      boolean side,
      ToolSession.@Nullable Notice notice,
      ToolClient.@Nullable Placement placement,
      ToolSession.@Nullable HostDraft draft,
      boolean pickLevel,
      String title) {
    int count = session.drawing().size();
    String next = sequenceInstruction(session, side, placement, draft, pickLevel, count);
    String hints = sequenceHints(session, placement, pickLevel, count);
    if (appendingPoints && draft != null && placement != null) {
      var existing = draft.ghost();
      if (count == 0 && !existing.isEmpty()) {
        var last = existing.getLast();
        title =
            horizontalSequence(draft)
                ? "Add point after X " + last.x() + ", Z " + last.z()
                : "Add point after " + last.x() + ", " + last.y() + ", " + last.z();
      }
      int number = existing.size() + count + (count < placement.max() ? 1 : 0);
      String pointStep = "Point " + number;
      compactCopy(pointStep + " · " + title, "", join(next, hints), session.drawingError());
      return;
    }
    if (placement == null) {
      if (session.tool() == null) copy(next, hints, null);
      else {
        String problem = notice == null ? null : notice.text();
        copy(problem != null || next.isEmpty() ? title : title + ": " + next, hints, problem);
      }
    } else {
      String stepTitle = sequenceStep(placement, pickLevel, count, horizontalSequence(draft));
      compactCopy(
          stepTitle,
          title,
          join(
              workerGuidance(session),
              next,
              session.sequenceExplanation(),
              heightHint(session, count),
              hints),
          session.drawingError());
      standaloneLevelPick = pickLevel && !session.busy();
      if (standaloneLevelPick) showInstruction(next);
    }
  }

  private static boolean horizontalSequence(ToolSession.@Nullable HostDraft draft) {
    return draft != null
        && draft.placement() instanceof ToolClient.Sequence
        && draft.footprint() != null;
  }

  private String workerGuidance(ToolSession session) {
    return session.tool() == null ? "" : workerGuidance;
  }

  private static String sequenceStep(
      ToolClient.Placement placement, boolean pickLevel, int count, boolean horizontal) {
    return pickLevel
        ? "Set level"
        : count < placement.min()
            ? step(count + 1, placement.min(), count == 0 ? "First point" : "Next point")
            : !horizontal && ((ToolClient.Sequence) placement).closed()
                ? "Close outline"
                : "Add another point";
  }

  private static String heightHint(ToolSession session, int count) {
    return session.previewsSequence() && count > 0 ? "Type 1 Y 7 to set point 1’s height." : "";
  }

  private String sequenceHints(
      ToolSession session, ToolClient.@Nullable Placement placement, boolean pickLevel, int count) {
    return pickLevel
        ? "Esc cancels"
        : placement == null
            ? session.tool() == null ? "Esc dismisses the notice" : "Enter finishes · Esc cancels"
            : keyHints(count != 0, count < placement.max() ? "Type X, Y, Z" : "");
  }

  private String sequenceInstruction(
      ToolSession session,
      boolean side,
      ToolClient.@Nullable Placement placement,
      ToolSession.@Nullable HostDraft draft,
      boolean pickLevel,
      int count) {
    String next;
    // Without a tool or a drawing, only an error brings the prompt up.
    if (session.tool() == null && placement == null) {
      next = Objects.requireNonNull(session.drawingError());
    } else if (placement == null) next = session.message();
    else if (pickLevel) {
      next = levelPickInstruction(session, side, Objects.requireNonNull(draft));
    } else if (horizontalSequence(draft)) {
      next = horizontalSequenceInstruction(side, placement, count);
    } else if (count < placement.min()) {
      int need = placement.min() - count;
      next =
          "Click to add a point. "
              + need
              + (need == 1 ? " more point needed." : " more points needed.");
    } else if (session.tool() != null && ((ToolClient.Sequence) placement).closed()) {
      next = "Click the first point to finish the outline, or use the finish button.";
    } else next = count < placement.max() ? "Click to add another point." : "";
    if (draft != null && !pickLevel && !draft.instructions().isEmpty())
      next = draft.instructions() + " " + next;
    return next;
  }

  private static String horizontalSequenceInstruction(
      boolean side, ToolClient.Placement placement, int count) {
    if (count >= placement.max()) return "";
    String keys = "Start typing X, Y, Z, then press Enter to place the point.";
    return keys + (side ? " Click in Top or 3D." : " Clicks use Top’s layer Y.");
  }

  private String levelPickInstruction(
      ToolSession session, boolean side, ToolSession.HostDraft draft) {
    String range = session.checkingLevelRange() ? CHECKING_LEVELS : session.levelRangeText();
    return session.busy()
        ? "Setting the level."
        : join(
            range == null ? "" : range,
            side ? sidePickInstruction(draft.instructions()) : PICK_LEVEL);
  }

  private void updatePickEditor(ToolSession session, ToolSession.@Nullable Notice notice) {
    compact(false);
    setVisible(true);
    trailing.setVisible(false);
    changeHeight.setVisible(false);
    footer.setVisible(true);
    buttons.setVisible(true);
    finish.setVisible(true);
    back.setVisible(true);
    finish.setText("Preview selection");
    showPick(false);
    buttonState(finish, "tools.pick", "Enter", null);
    buttonState(back, "tools.draw-remove", "Backspace", null);
    buttonState(cancel, "tools.cancel", "Esc", null);
    noticeControls(session, notice);
    copy(
        "Pick elements for this tool.",
        "Select an element in the preview or Site, then add it.",
        notice == null ? null : notice.text());
  }

  /// The pick editor and station pointing each take the whole prompt while they run.
  private boolean tookPrompt(ToolSession session, ToolSession.@Nullable Notice notice) {
    if (pickEditor != null) updatePickEditor(session, notice);
    else if (stations != null
        && stations.phase() != StationGesture.Phase.IDLE
        && session.tool() != null
        && !session.needsDrawing()) updateStations(session, stations, notice);
    else return false;
    return true;
  }

  /// The steps of pointing at stations: the element where the tool asks for one, then From and To.
  /// Finish stays, since a tool need not be given every station. Back and Escape walk the steps in
  /// reverse, so neither Finish nor Cancel claims a key they use.
  private void updateStations(
      ToolSession session, StationGesture stations, ToolSession.@Nullable Notice notice) {
    var phase = stations.phase();
    compact(true);
    setVisible(true);
    trailing.setVisible(false);
    changeHeight.setVisible(false);
    footer.setVisible(true);
    buttons.setVisible(true);
    cancel.setVisible(true);
    back.setVisible(stations.pointing());
    backWhy.setVisible(false);
    finishWhy.setVisible(false);
    finishButton(session, refusal == null ? session.finishRefusal() : null);
    offerPick(session);
    buttonState(back, "tools.draw-remove", "Backspace", null);
    buttonState(cancel, "tools.cancel", "Esc", session.unavailableReason("cancel"));
    if (phase != StationGesture.Phase.ELEMENT) cancel.setToolTipText(cancel.getText());
    noticeControls(session, notice);
    int total = session.picks().isEmpty() ? 2 : 3;
    String heading =
        switch (phase) {
          case ELEMENT -> step(1, total, "Pick an element");
          case FROM -> step(total - 1, total, "From station");
          case NUMBERS ->
              stations.missing().isEmpty()
                  ? step(total, total, "Finish")
                  : step(total - 1, total, "Stations as numbers");
          default -> step(total, total, "To station");
        };
    compactCopy(
        heading,
        name(session),
        stationText(session, stations),
        notice == null ? null : notice.text());
    // Once the stations are numbers, Return and Escape mean Finish and Cancel again.
    if (phase == StationGesture.Phase.NUMBERS) return;
    // Return and Escape act on the steps, so the buttons must not claim them.
    finishKey.setVisible(false);
    finish.setToolTipText(finish.getText());
    if (phase != StationGesture.Phase.ELEMENT) cancelKey.setVisible(false);
  }

  /// The step in words, with the stations by number.
  private String stationText(ToolSession session, StationGesture stations) {
    var at = stations.at();
    var from = stations.from();
    String keys = "Click the line, or use the arrow keys and press Enter.";
    String range =
        session.ranges().size() > 1 && stations.line().isPresent()
            ? "Range " + stations.line().get().range() + "."
            : "";
    return switch (stations.phase()) {
      case IDLE -> "";
      case ELEMENT ->
          "Click a "
              + String.join(" or ", session.picks().getFirst().kinds())
              + " in the view, or select it in Site and use Pick elements.\nEsc cancels";
      case FROM ->
          join(
              range,
              at.isPresent() ? "Station " + at.getAsLong() + "." : "",
              keys + (session.picks().isEmpty() ? "" : " Esc goes back."));
      case TO ->
          join(
              range,
              "From station "
                  + from.getAsLong()
                  + (at.isPresent() && !at.equals(from) ? " to " + at.getAsLong() : "")
                  + ".",
              stations.single()
                  ? "A span needs a second station. Edit range takes a span of one."
                  : "",
              keys + " Esc goes back.");
      case SENDING ->
          join(range, "Stations " + from.getAsLong() + " and " + stations.to().getAsLong() + ".");
      case NUMBERS ->
          stations.missing().isEmpty()
              ? "Only Finish is left."
              : "Give the stations of "
                  + String.join(" and ", stations.missing())
                  + " as numbers with Edit range.";
    };
  }

  private static String sidePickInstruction(String level) {
    return "Click the height to set the " + level.toLowerCase(Locale.ROOT);
  }

  private void updateBox(ToolSession session, boolean side) {
    var points = session.drawing();
    boolean firstCorner = points.isEmpty();
    boolean measuringSize =
        measurementState.visible()
            && (measurementState.dimension() == MeasurementModel.Dimension.WIDTH
                || measurementState.dimension() == MeasurementModel.Dimension.LENGTH);
    String failure =
        measurementState.error() == null ? session.drawingError() : measurementState.error();
    BoxInstructions instructions;
    if (session.redrawingBox()) {
      instructions = redrawBoxInstructions(session, firstCorner);
    } else if (session.footprintLevelStep()
        && (!measurementState.visible()
            || measurementState.dimension() == MeasurementModel.Dimension.LEVEL)) {
      updateBoxLevel(session, side, failure);
      return;
    } else if (measuringSize || !session.heightStep()) {
      instructions = boxCornerInstructions(session, firstCorner, measuringSize);
    } else {
      updateBoxHeight(session, failure);
      return;
    }
    String hints =
        measurementHints().isEmpty()
            ? keyHints(
                session.backReason() == null,
                points.size() >= Objects.requireNonNull(session.placement()).max()
                    ? ""
                    : session.drawingFootprint() ? "Type X, Z" : "Type X, Y, Z")
            : measurementHints();
    compactCopy(
        instructions.heading(),
        name(session),
        join(instructions.directions(), instructions.facts(), hints),
        failure);
  }

  private record BoxInstructions(String heading, String directions, String facts) {}

  private BoxInstructions redrawBoxInstructions(ToolSession session, boolean firstCorner) {
    // Only a host drawing is redrawn.
    var draft = Objects.requireNonNull(session.hostDraft());
    String heading = step(firstCorner ? 1 : 2, 2, firstCorner ? "First corner" : "Opposite corner");
    String directions =
        session.drawing().size() == 2
            ? ""
            : firstCorner
                ? session.drawingFootprint()
                    ? "Click the ground or type X and Z."
                    : "Click a corner or type X, Y, and Z."
                : "Move the pointer or type a size.";
    String facts = "";
    if (!session.drawingFootprint())
      facts = boxLevels(draft.ghost().getFirst().y(), draft.ghost().getLast().y()) + " kept";
    if (!draft.instructions().isEmpty() && firstCorner) directions += " " + draft.instructions();
    return new BoxInstructions(heading, directions, facts);
  }

  private BoxInstructions boxCornerInstructions(
      ToolSession session, boolean firstCorner, boolean measuringSize) {
    int total = session.drawingFootprint() && session.footprintLevel() == null ? 2 : 3;
    String heading =
        step(firstCorner ? 1 : 2, total, firstCorner ? "First corner" : "Opposite corner");
    String directions =
        measuringSize
            ? "Move the pointer or type the "
                + measurementState.label().toLowerCase(Locale.ROOT)
                + "."
            : firstCorner
                ? session.drawingFootprint()
                    ? "Click the ground or type X and Z."
                    : "Click a corner or type X, Y, and Z."
                : "Move the pointer or type a size.";
    var draft = session.hostDraft();
    if (firstCorner && draft != null && !draft.instructions().isEmpty())
      directions += " " + draft.instructions();
    return new BoxInstructions(heading, directions, "");
  }

  private void updateBoxLevel(ToolSession session, boolean side, @Nullable String failure) {
    var level = Objects.requireNonNull(session.footprintLevel()).name().toLowerCase(Locale.ROOT);
    String directions =
        side
            ? sidePickInstruction(level)
            : "Click ground to set the " + level + ", or switch to Side for an exact height";
    String range = session.checkingLevelRange() ? CHECKING_LEVELS : session.levelRangeText();
    compactCopy(
        step(3, 3, "Pick " + level),
        name(session) + (defaultLevel ? " · default " + session.footprintLevelText() : ""),
        join(range == null ? "" : range, directions, measurementHints()),
        failure);
    if (session.needsFootprintLevelPick()) showInstruction(directions);
  }

  private void updateBoxHeight(ToolSession session, @Nullable String failure) {
    var points = session.drawing();
    var name = name(session);
    var title = session.heightOnly() ? name : step(3, 3, "Change height");
    var suffix = session.heightOnly() ? "" : name;
    long first = points.getFirst().y(), last = points.getLast().y();
    String facts = boxLevels(Math.min(first, last), Math.max(first, last));
    String directions = session.adjustableHeight() ? "Drag up or down, or type a height." : "";
    compactCopy(title, suffix, join(facts, directions, measurementHints()), failure);
  }

  private String measurementHints() {
    return measurementState.visible()
            && (measurementState.dimension() == MeasurementModel.Dimension.WIDTH
                || measurementState.dimension() == MeasurementModel.Dimension.LENGTH
                || measurementState.dimension() == MeasurementModel.Dimension.HEIGHT
                || measurementState.dimension() == MeasurementModel.Dimension.LEVEL)
        ? MEASUREMENT_KEYS
        : "";
  }

  /// The counter leads the heading of every step, so it is always in the same place.
  private static String step(int number, int total, String what) {
    return "Step " + number + " of " + total + " · " + what;
  }

  private String keyHints(boolean canBack, String extra) {
    return (finish.isVisible() && unavailable(finish) == null ? "Enter · " : "")
        + (canBack ? "Backspace · " : "")
        + "Esc"
        + (extra.isEmpty() ? "" : " · " + extra);
  }

  private static String join(String... lines) {
    var text = new StringBuilder();
    for (String line : lines) {
      if (line.isEmpty()) continue;
      if (!text.isEmpty()) text.append('\n');
      text.append(line);
    }
    return text.toString();
  }

  private static String boxLevels(long bottom, long top) {
    return "Box bottom Y " + bottom + " · Box top Y " + top;
  }

  private String name(ToolSession session) {
    if (session.hostDraft() != null) return session.hostDraft().title();
    if (title != null) return title;
    if (session.tool() == null) return "Tool";
    String name = session.tool().name().replace('_', ' ').replace('-', ' ');
    return Character.toUpperCase(name.charAt(0)) + name.substring(1);
  }

  private void compactCopy(String title, String suffix, String hints, @Nullable String failure) {
    compact(true);
    int separator = title.indexOf(" · ");
    stage.setText(separator < 0 ? suffix : title.substring(0, separator));
    stage.setVisible(!stage.getText().isEmpty());
    compactTitle.setText(separator < 0 ? title : title.substring(separator + 3));
    compactTitle.setToolTipText(hints.replace('\n', ' '));
    String accessibleName =
        separator < 0 && !suffix.isEmpty()
            ? suffix + " · " + title
            : title + (suffix.isEmpty() ? "" : " · " + suffix);
    render(accessibleName, hints, failure);
  }

  private void showInstruction(String text) {
    if (!text.equals(instruction.getText())) instruction.setText(text);
    instruction.setVisible(!text.isEmpty());
  }

  private void copy(String instructions, String hints, @Nullable String failure) {
    if (!compact && !instructions.equals(step.getText())) step.setText(instructions);
    render(instructions, hints, failure);
  }

  private static boolean keyboardHint(String text) {
    return text.startsWith("Enter")
        || text.startsWith("Backspace")
        || text.startsWith("Esc")
        || text.startsWith("Tab")
        || text.contains("(Esc)");
  }

  /// Shows a key only where it acts: Esc while Cancel can run, Enter while the finish button can.
  private void showButtonKeys() {
    cancelKey.setVisible(compact && cancel.isVisible() && unavailable(cancel) == null);
    finishKey.setVisible(compact && finish.isVisible() && unavailable(finish) == null);
  }

  private void render(String name, String guidance, @Nullable String failure) {
    var sentence = new StringBuilder();
    if (noPickCandidates) sentence.append(ToolSession.NO_PICK_CANDIDATES);
    var keyHints = new StringBuilder();
    for (var line : guidance.split("\\n")) {
      String text = line.trim();
      if (text.isEmpty()) continue;
      boolean keyboard = keyboardHint(text);
      var destination = keyboard ? keyHints : sentence;
      if (!destination.isEmpty()) destination.append('\n');
      destination.append(text);
    }
    instruction.setText(sentence.toString());
    instruction.setVisible(!sentence.isEmpty());
    keys.setText(keyHints.toString());
    keys.setToolTipText(keyHints.toString());
    keys.setVisible(!keyHints.isEmpty());
    showButtonKeys();
    error.setText(failure == null ? "" : failure);
    error.setVisible(failure != null);
    getAccessibleContext()
        .setAccessibleName(
            sentence.indexOf(CHECKING_LEVELS) >= 0 ? name + " · " + CHECKING_LEVELS : name);
    var accessible = new StringBuilder();
    if (!sentence.isEmpty()) accessible.append(sentence);
    if (failure != null) {
      if (accessible.length() > 0) accessible.append('\n');
      accessible.append(failure);
    }
    if (!keyHints.isEmpty()) {
      if (accessible.length() > 0) accessible.append('\n');
      accessible.append(keyHints);
    }
    getAccessibleContext().setAccessibleDescription(accessible.toString());
    revalidate();
  }

  private static GridBagConstraints buttonCell(int x, int y, int left, int top) {
    var placement = new GridBagConstraints();
    placement.gridx = x;
    placement.gridy = y;
    placement.anchor = GridBagConstraints.LINE_END;
    placement.insets = new Insets(top, left, 0, 0);
    return placement;
  }

  private static GridBagConstraints keyCell(int x, int y, int top) {
    var placement = buttonCell(x, y, StudioTheme.px("space-4"), top);
    placement.anchor = GridBagConstraints.LINE_START;
    return placement;
  }

  /// Stacks the buttons, and gives picking a row of its own where the first row then has no room.
  private void stackWithin(boolean stacked, int width) {
    stackButtons(stacked, false);
    if (pickStart.isVisible() && buttons.getPreferredSize().width > width)
      stackButtons(stacked, true);
  }

  /// Stacked, the finish button sits under Cancel and each key stays in the column after its
  /// button, so Esc and Enter line up and the reason takes the columns before them. Picking leads
  /// the first row, or takes a row of its own above it where that row has no room.
  private void stackButtons(boolean stacked, boolean pickAbove) {
    var layout = (GridBagLayout) buttons.getLayout();
    int gap = StudioTheme.px("space-2");
    int first = pickStart.isVisible() && !pickAbove ? 2 : 0;
    int top = pickAbove ? 1 : 0;
    int below = pickAbove ? gap : 0;
    layout.setConstraints(back, buttonCell(first, top, 0, below));
    int cancelColumn = first + 1;
    if (backWhy.isVisible()) {
      layout.setConstraints(backWhy, buttonCell(cancelColumn, top, gap, below));
      cancelColumn++;
    }
    layout.setConstraints(cancel, buttonCell(cancelColumn, top, gap, below));
    layout.setConstraints(cancelKey, keyCell(cancelColumn + 1, top, below));
    placePick(layout, pickAbove, cancelColumn);
    if (stacked) {
      if (finishWhy.isVisible()) {
        var reason = buttonCell(0, top + 1, 0, gap);
        reason.gridwidth = cancelColumn;
        layout.setConstraints(finishWhy, reason);
      }
      layout.setConstraints(finish, buttonCell(cancelColumn, top + 1, gap, gap));
      layout.setConstraints(finishKey, keyCell(cancelColumn + 1, top + 1, gap));
    } else {
      // A wider gap after Esc keeps it reading as Cancel's key rather than the next button's.
      int afterKey = StudioTheme.px("space-8");
      int finishColumn = cancelColumn + 2;
      if (finishWhy.isVisible()) {
        layout.setConstraints(finishWhy, buttonCell(finishColumn, 0, afterKey, 0));
        finishColumn++;
      }
      layout.setConstraints(
          finish, buttonCell(finishColumn, 0, finishWhy.isVisible() ? gap : afterKey, 0));
      layout.setConstraints(finishKey, keyCell(finishColumn + 1, 0, 0));
    }
    buttons.invalidate();
  }

  /// On its own row the button ends where Cancel does and its key joins the other keys.
  private void placePick(GridBagLayout layout, boolean above, int cancelColumn) {
    var button = buttonCell(0, 0, 0, 0);
    var key = keyCell(above ? cancelColumn + 1 : 1, 0, 0);
    if (above) button.gridwidth = cancelColumn + 1;
    else {
      // As after Esc, a wider gap keeps the key from reading as the next button's.
      var last = pickKey.isVisible() ? key : button;
      last.insets.right = StudioTheme.px("space-8");
    }
    layout.setConstraints(pickStart, button);
    layout.setConstraints(pickKey, key);
  }

  /// The room picking takes at the head of the first row, with the gap after it.
  private int pickWidth() {
    return pickStart.isVisible()
        ? pickStart.getPreferredSize().width + keyWidth(pickKey) + StudioTheme.px("space-8")
        : 0;
  }

  private static void wrapReason(JTextArea area, String text, int width) {
    area.setText(text == null ? "" : text);
    area.setPreferredSize(null);
    if (text == null || text.isEmpty()) return;
    int constrained = Math.max(1, Math.min(width, oneLineWidth(area)));
    area.setSize(constrained, Short.MAX_VALUE);
    int height = area.getPreferredSize().height;
    area.setPreferredSize(new Dimension(constrained, height));
    area.setSize(constrained, height);
  }

  /// The width the area needs to show its text unwrapped. The wrapping view breaks a line that the
  /// font metrics alone say fits, so a short reason measured that way came out on two lines.
  private static int oneLineWidth(JTextArea area) {
    if (!area.getLineWrap()) return area.getPreferredSize().width;
    area.setLineWrap(false);
    int width = area.getPreferredSize().width;
    area.setLineWrap(true);
    return width;
  }

  private static int preferredTextWidth(JTextArea area) {
    var metrics = area.getFontMetrics(area.getFont());
    int width = 0;
    for (var line : area.getText().split("\\n")) width = Math.max(width, metrics.stringWidth(line));
    var insets = area.getInsets();
    return width + insets.left + insets.right;
  }

  public Dimension fit(int available) {
    if (compact) return fitCompact(available);
    var insets = getInsets();
    int width = Math.max(1, available - insets.left - insets.right);
    var layout = (BorderLayout) getLayout();
    var copyLayout = (BorderLayout) copy.getLayout();
    var actionsLayout = (BorderLayout) footerActions.getLayout();
    int minimumTextWidth = StudioTheme.px("inspector-label-max-width");
    if (buttons.isVisible() && finish.isVisible()) {
      finish.setPreferredSize(null);
      wrapReason(finishWhy, finishWhy.getToolTipText(), width);
      stackButtons(false, false);
    }
    int buttonWidth = buttons.isVisible() ? buttons.getPreferredSize().width : 0;
    int fieldWidth =
        measurementControl.isVisible() ? measurementControl.getPreferredSize().width : 0;
    boolean shareMeasurementRow =
        fieldWidth > 0
            && buttons.isVisible()
            && fieldWidth + actionsLayout.getHgap() + buttonWidth <= width;
    int footerWidth =
        shareMeasurementRow
            ? fieldWidth + actionsLayout.getHgap() + buttonWidth
            : Math.max(fieldWidth, buttonWidth);
    int naturalKeyWidth = keys.isVisible() ? preferredTextWidth(keys) : 0;
    int keyWidth =
        keys.isVisible()
            ? Math.min(
                naturalKeyWidth, Math.max(1, width - minimumTextWidth - copyLayout.getHgap()))
            : 0;
    int minimumCopyWidth =
        minimumTextWidth + (keys.isVisible() ? keyWidth + copyLayout.getHgap() : 0);
    boolean inline = inlineFooter(minimumCopyWidth, layout, footerWidth, width);
    int actionWidth = inline ? shareMeasurementRow ? buttonWidth : footerWidth : width;
    fitButtons(actionWidth, buttonWidth);
    placeMeasurement(shareMeasurementRow);
    placeFooter(inline);
    sizeEditor(inline ? footerWidth : width);
    return measurePrompt(width, insets, layout, copyLayout, inline, keyWidth);
  }

  private boolean inlineFooter(
      int minimumCopyWidth, BorderLayout layout, int footerWidth, int width) {
    return compact
        && buttons.isVisible()
        && !trailing.isVisible()
        && minimumCopyWidth + layout.getHgap() + footerWidth <= width;
  }

  private Dimension measurePrompt(
      int width,
      Insets insets,
      BorderLayout layout,
      BorderLayout copyLayout,
      boolean inline,
      int keyWidth) {
    int accessoryWidth = 0;
    int accessoryHeight = 0;
    if (inline) {
      var size = footer.getPreferredSize();
      accessoryWidth = size.width + layout.getHgap();
      accessoryHeight = size.height;
    } else if (trailing.isVisible()) {
      var size = trailing.getPreferredSize();
      accessoryWidth = size.width + layout.getHgap();
      accessoryHeight = size.height;
    }
    int copyWidth = Math.max(1, width - accessoryWidth);
    int textWidth =
        Math.max(1, copyWidth - (keys.isVisible() ? keyWidth + copyLayout.getHgap() : 0));
    if (compact) {
      compactTitle.setPreferredSize(null);
      compactTitle.setFont(StudioTheme.font("ui-title"));
      stage.setVisible(!stage.getText().isEmpty());
    }
    summary.setSize(textWidth, Short.MAX_VALUE);
    int summaryHeight = 0;
    for (var component : summary.getComponents()) {
      if (!component.isVisible()) continue;
      component.setSize(textWidth, Short.MAX_VALUE);
      var size = component.getPreferredSize();
      summaryHeight += size.height;
      component.setSize(textWidth, size.height);
    }
    summary.setSize(textWidth, summaryHeight);
    int keyHeight = 0;
    if (keys.isVisible()) {
      keys.setSize(keyWidth, Short.MAX_VALUE);
      keyHeight = keys.getPreferredSize().height;
      keys.setSize(keyWidth, keyHeight);
    }
    copy.setSize(copyWidth, Math.max(summaryHeight, keyHeight));
    int contentHeight = Math.max(Math.max(summaryHeight, keyHeight), accessoryHeight);
    int height = insets.top + insets.bottom + contentHeight;
    if (!inline && footer.isVisible() && footer.getPreferredSize().height > 0)
      height += layout.getVgap() + footer.getPreferredSize().height;
    return new Dimension(width + insets.left + insets.right, height);
  }

  private static int visibleWidth(JComponent component) {
    return component.isVisible() ? component.getPreferredSize().width : 0;
  }

  private static int visibleCount(JComponent... components) {
    int count = 0;
    for (var component : components) if (component.isVisible()) count++;
    return count;
  }

  private void fitButtons(int actionWidth, int buttonWidth) {
    if (buttons.isVisible() && finish.isVisible()) {
      if (backWhy.isVisible() && buttonWidth > actionWidth) backWhy.setVisible(false);
      int gap = StudioTheme.px("space-2");
      int backWidth = visibleWidth(back);
      int cancelWidth = visibleWidth(cancel);
      int finishWidth = finish.getPreferredSize().width;
      int backReasonWidth = visibleWidth(backWhy);
      int finishReasonWidth = visibleWidth(finishWhy);
      int pickWidth = pickWidth();
      int unstackedWidth =
          pickWidth
              + backWidth
              + backReasonWidth
              + cancelWidth
              + finishReasonWidth
              + finishWidth
              + gap * visibleCount(back, backWhy, cancel, finishWhy);
      int reasonCapacity =
          actionWidth
              - pickWidth
              - backWidth
              - backReasonWidth
              - cancelWidth
              - finishWidth
              - gap * (visibleCount(back, backWhy, cancel) + 1);
      boolean wrapButtons =
          unstackedWidth > actionWidth
              || finishWhy.isVisible() && reasonCapacity < 2 * StudioTheme.px("control-height");
      if (wrapButtons && backWhy.isVisible()) {
        int backRowWidth =
            backWidth + backReasonWidth + cancelWidth + gap * visibleCount(back, backWhy);
        if (backRowWidth > actionWidth) backWhy.setVisible(false);
      }
      if (wrapButtons)
        reasonCapacity = actionWidth - finishWidth - (finishWhy.isVisible() ? gap : 0);
      wrapReason(finishWhy, finishWhy.getToolTipText(), Math.max(1, reasonCapacity));
      stackWithin(wrapButtons, actionWidth);
      limitFinishWidth(actionWidth, gap, wrapButtons);
    }
  }

  private void limitFinishWidth(int actionWidth, int gap, boolean wrapButtons) {
    var natural = finish.getPreferredSize();
    int buttonWidthAfterLayout = buttons.getPreferredSize().width;
    int maxFinish =
        wrapButtons
            ? actionWidth - (finishWhy.isVisible() ? finishWhy.getPreferredSize().width + gap : 0)
            : actionWidth - (buttonWidthAfterLayout - natural.width);
    maxFinish = Math.max(StudioTheme.px("control-height-compact"), maxFinish);
    if (natural.width > maxFinish)
      finish.setPreferredSize(new Dimension(maxFinish, natural.height));
  }

  private void fitCompactButtons(int maxButtons, int buttonGap) {
    if (buttons.isVisible() && finish.isVisible()) {
      finish.setPreferredSize(null);
      if (finish.getClientProperty("studio.fullLabel") instanceof String label)
        finish.setText(label);
      if (finishWhy.isVisible()) wrapReason(finishWhy, finishWhy.getToolTipText(), maxButtons);
      stackButtons(false, false);
      int backWidth = visibleWidth(back);
      int cancelWidth = visibleWidth(cancel) + keyWidth(cancelKey);
      int finishWidth = finish.getPreferredSize().width + keyWidth(finishKey);
      int backReasonWidth = visibleWidth(backWhy);
      if (backWhy.isVisible()
          && backWidth + backReasonWidth + cancelWidth + 2 * buttonGap > maxButtons) {
        backWhy.setVisible(false);
        backReasonWidth = 0;
      }
      boolean stackedFinish = finishWhy.isVisible();
      if (finishWhy.isVisible()) {
        // Stacked, the keys share a column, so the widest of them is beside the finish. Picking's
        // key joins them where it has a row of its own, which isn't decided yet.
        int keyColumn =
            Math.max(keyWidth(pickKey), Math.max(keyWidth(cancelKey), keyWidth(finishKey)));
        int reasonWidth =
            Math.max(1, maxButtons - finish.getPreferredSize().width - keyColumn - buttonGap);
        wrapReason(finishWhy, finishWhy.getToolTipText(), reasonWidth);
      } else {
        int unstackedWidth =
            pickWidth()
                + backWidth
                + backReasonWidth
                + cancelWidth
                + finishWidth
                + buttonGap
                    * ((back.isVisible() ? 1 : 0)
                        + (backWhy.isVisible() ? 1 : 0)
                        + (cancel.isVisible() ? 1 : 0)
                        + 1);
        stackedFinish = unstackedWidth > maxButtons;
      }
      stackWithin(stackedFinish, maxButtons);
      limitCompactFinishWidth(maxButtons, stackedFinish);
    }
  }

  private static int keyWidth(JLabel key) {
    return key.isVisible() ? key.getPreferredSize().width + StudioTheme.px("space-4") : 0;
  }

  private void limitCompactFinishWidth(int maxButtons, boolean stackedFinish) {
    var natural = finish.getPreferredSize();
    int buttonWidthAfterLayout = buttons.getPreferredSize().width;
    int maxFinish =
        stackedFinish && !finishWhy.isVisible()
            ? maxButtons
            : maxButtons - (buttonWidthAfterLayout - natural.width);
    maxFinish = Math.max(StudioTheme.px("control-height-compact"), maxFinish);
    if (natural.width > maxFinish
        && finish.getClientProperty("studio.fullLabel") instanceof String label) {
      int suffix = label.indexOf(" at level ");
      if (suffix > 0) {
        finish.setText(label.substring(0, suffix));
        natural = finish.getPreferredSize();
      }
    }
    if (natural.width > maxFinish)
      finish.setPreferredSize(new Dimension(maxFinish, natural.height));
  }

  private void measureCompactSummary(int stepWidth) {
    summary.setSize(stepWidth, Short.MAX_VALUE);
    int summaryHeight = 0;
    for (var component : summary.getComponents()) {
      if (!component.isVisible()) continue;
      component.setSize(stepWidth, Short.MAX_VALUE);
      if (component == heading) {
        int headingHeight = 0;
        if (stage.isVisible()) {
          stage.setSize(stepWidth, Short.MAX_VALUE);
          headingHeight += stage.getPreferredSize().height;
        }
        if (compactTitle.isVisible()) {
          compactTitle.setSize(stepWidth, Short.MAX_VALUE);
          headingHeight += compactTitle.getPreferredSize().height;
        }
        component.setPreferredSize(new Dimension(stepWidth, headingHeight));
      }
      var size = component.getPreferredSize();
      summaryHeight += size.height;
      component.setSize(stepWidth, size.height);
    }
    summary.setPreferredSize(new Dimension(stepWidth, summaryHeight));
    summary.setSize(stepWidth, summaryHeight);
    summary.doLayout();
    heading.doLayout();
  }

  private int measureCompactActions(int width, int fieldWidth, int actionGap) {
    int buttonWidth = buttons.isVisible() ? buttons.getPreferredSize().width : 0;
    int buttonHeight = buttons.isVisible() ? buttons.getPreferredSize().height : 0;
    int fieldHeight = fieldWidth == 0 ? 0 : measurementControl.getPreferredSize().height;
    boolean stackedActions =
        fieldWidth > 0 && buttonWidth > 0 && fieldWidth + 3 * actionGap + buttonWidth > width;
    arrangeCompactActions(stackedActions);
    int actionWidth =
        stackedActions
            ? Math.max(fieldWidth, buttonWidth)
            : buttonWidth + (fieldWidth == 0 ? 2 * actionGap : fieldWidth + 3 * actionGap);
    int actionHeight =
        stackedActions
            ? fieldHeight + StudioTheme.px("space-4") + buttonHeight
            : Math.max(buttonHeight, fieldHeight);
    actions.setPreferredSize(new Dimension(actionWidth, actionHeight));
    return actionWidth;
  }

  /// The instruction is the strip's main line, so it keeps one line beside the controls when it
  /// fits there. One wider than half the strip wraps beside them rather than pushing them below.
  private int compactStepWidth(int width, int fieldWidth, int actionWidth, int gap) {
    int stepMinimum =
        fieldWidth > 0
            ? Math.min(fieldWidth, width)
            : StudioTheme.px("inspector-label-max-width") + StudioTheme.px("space-32");
    int natural = summaryLineWidth();
    if (natural <= width / 2) stepMinimum = Math.max(stepMinimum, natural);
    int inlineWidth = width - actionWidth - (actionWidth > 0 ? gap : 0);
    return inlineWidth >= stepMinimum ? inlineWidth : width;
  }

  private int summaryLineWidth() {
    int width = stage.isVisible() ? stage.getPreferredSize().width : 0;
    for (var area : List.of(compactTitle, instruction, error))
      if (area.isVisible()) width = Math.max(width, oneLineWidth(area));
    return width;
  }

  private Dimension fitCompact(int available) {
    var insets = getInsets();
    int width = Math.max(1, available - insets.left - insets.right);
    int gap = StudioTheme.px("space-16");
    int buttonGap = StudioTheme.px("space-8");
    int fieldWidth =
        measurementControl.isVisible() ? measurementControl.getPreferredSize().width : 0;
    int actionGap = StudioTheme.px("space-8");
    // FlowLayout keeps both edge gaps even when the measurement is hidden.
    int rowGaps = fieldWidth == 0 ? 2 * actionGap : 3 * actionGap;
    int maxButtons = Math.max(1, width - fieldWidth - rowGaps);
    fitCompactButtons(maxButtons, buttonGap);

    int actionWidth = measureCompactActions(width, fieldWidth, actionGap);

    measureCompactSummary(compactStepWidth(width, fieldWidth, actionWidth, gap));
    var bandSize = compactBand.preferredSizeAt(width);
    var typed = activeEditor();
    footer.setVisible(recovery.isVisible() || typed != null && typed.isVisible());
    sizeEditor(width);
    int height = insets.top + insets.bottom + bandSize.height;
    if (footer.isVisible() && footer.getPreferredSize().height > 0)
      height += ((BorderLayout) getLayout()).getVgap() + footer.getPreferredSize().height;
    return new Dimension(width + insets.left + insets.right, height);
  }
}
