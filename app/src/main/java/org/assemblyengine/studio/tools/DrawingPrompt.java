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
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.ui.WrapRow;
import org.assemblyengine.studio.ui.kit.NumberField;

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
  private final JPanel buttons = new StudioPanel(new GridBagLayout());
  private final JPanel actions =
      new StudioPanel(
          new java.awt.FlowLayout(java.awt.FlowLayout.LEADING, StudioTheme.px("space-8"), 0));
  private final WrapRow compactBand = new WrapRow(StudioTheme.px("space-16"));
  private final JPanel recovery = new StudioPanel();
  private final JButton nextStep = Buttons.secondary("", Buttons.Height.COMPACT);
  private final JButton details = Buttons.quiet("Details", Buttons.Height.COMPACT);
  private final JButton dismiss = Buttons.quiet("Dismiss", Buttons.Height.COMPACT);
  private ToolSession.Notice externalNotice;
  private final JButton finish = Buttons.primary("", Buttons.Height.COMPACT);
  private final JButton back = Buttons.quiet("Back", Buttons.Height.COMPACT);
  private final JButton cancel = Buttons.quiet("Cancel", Buttons.Height.COMPACT);
  private final NumberField measurementField = new NumberField("Width in blocks", 1, "blocks");
  private final JLabel measurementLabel = Ui.small("Width", "text-muted");
  private final JPanel measurementControl =
      new StudioPanel(new BorderLayout(StudioTheme.px("space-4"), 0));
  private final JLabel backWhy = Ui.small("", "text-muted");
  private final JTextArea finishWhy = line("ui-caption", "text-muted");
  private final JLabel stage = new JLabel();
  private final JTextArea compactTitle = line("ui-title", "text-primary");
  private final JPanel heading = new StudioPanel();
  private static final String PICK_LEVEL =
      "Click ground, or switch to Side to pick an exact height";
  private static final String CHECKING_LEVELS = "Checking reachable levels…";
  private static final String WRITES_DESIGN = "Writes to this design file.";
  private boolean compact;
  private boolean defaultLevel;
  private boolean drawing;
  private Point drawingPointer;
  private String workerResult;
  private Function<String, String> refusal;
  private String title;
  private boolean standaloneLevelPick;
  private JComponent pickEditor;
  private JComponent coordinateField;
  private MeasurementModel.State measurementState =
      new MeasurementModel.State(false, MeasurementModel.Dimension.NONE, "", 0, null, null);
  private java.util.function.Consumer<String> measurementEdit = text -> {};

  public DrawingPrompt() {
    super(new BorderLayout(StudioTheme.px("space-8"), StudioTheme.px("space-4")));
    StudioTheme.bg(this, "surface-panel");
    int x = StudioTheme.px("space-12"), y = StudioTheme.px("space-8");
    setBorder(
        javax.swing.BorderFactory.createCompoundBorder(
            Ui.line(StudioTheme.px("stroke-hairline"), 0, 0, 0), Ui.pad(y, x, y, x)));
    copy.setOpaque(false);
    copy.setLayout(new BorderLayout(StudioTheme.px("space-8"), 0));
    summary.setOpaque(false);
    summary.setLayout(new java.awt.GridBagLayout());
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
      var constraints = new java.awt.GridBagConstraints();
      constraints.gridx = 0;
      constraints.gridy = rowIndex;
      constraints.weightx = 1;
      constraints.fill = java.awt.GridBagConstraints.HORIZONTAL;
      constraints.anchor = java.awt.GridBagConstraints.NORTHWEST;
      summary.add(summaryRows.get(rowIndex), constraints);
    }
    copy.add(summary, BorderLayout.CENTER);
    copy.add(keys, BorderLayout.LINE_END);
    add(copy, BorderLayout.CENTER);
    trailing.setOpaque(false);
    changeHeight.setVisible(false);
    changeHeight.setToolTipText("Change height (H)");
    changeHeight.setActionCommand("inspector.changeHeight");
    changeHeight.putClientProperty("studio.actionId", "inspector.changeHeight");
    trailing.add(changeHeight, BorderLayout.NORTH);
    add(trailing, BorderLayout.EAST);
    footer.setOpaque(false);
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
    footer.add(measurementControl, BorderLayout.NORTH);
    buttons.add(back);
    buttons.add(backWhy, buttonGap);
    buttons.add(cancel, buttonGap);
    finish.setName("drawingFinish");
    buttons.add(finishWhy, buttonGap);
    buttons.add(finish, buttonGap);
    footer.add(buttons, BorderLayout.LINE_END);
    add(footer, BorderLayout.SOUTH);
    setVisible(false);
    FocusReturn.install(this);
  }

  public NumberField measurementField() {
    return measurementField;
  }

  public void onMeasurementEdit(java.util.function.Consumer<String> listener) {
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
      measurementField.setDraftInvalidMessage(state.error());
      measurementField.setDisabledReason(busy ? "Wait for the tool operation to finish." : null);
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

  public void throughPointer(Point next) {
    if (next != null && (!drawing || !super.contains(next.x, next.y) || contains(next.x, next.y)))
      next = null;
    if (java.util.Objects.equals(drawingPointer, next)) return;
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
    coordinateField = field;
    if (pickEditor == null) footer.add(field, BorderLayout.NORTH);
  }

  public void picking(JComponent editor) {
    if (pickEditor == editor) return;
    var previous = pickEditor == null ? coordinateField : pickEditor;
    if (previous != null) footer.remove(previous);
    pickEditor = editor;
    var current = pickEditor == null ? coordinateField : pickEditor;
    if (current != null) footer.add(current, BorderLayout.NORTH);
  }

  public void title(String value) {
    title = value;
  }

  public void workerResult(String label) {
    workerResult = label;
  }

  public void commands(
      Function<String, String> unavailable, java.util.function.Consumer<String> run) {
    refusal = unavailable;
    bind(finish, "tools.commit", run);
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
    getActionMap().put("finish", click(finish));
    getActionMap().put("back", click(back));
    getActionMap().put("changeHeight", click(changeHeight));
    getActionMap()
        .put(
            "cancel",
            new AbstractAction() {
              @Override
              public void actionPerformed(java.awt.event.ActionEvent event) {
                boolean canCancel = cancel.isVisible() && unavailable(cancel) == null;
                if (drawing && canCancel) cancel.doClick(0);
                else if (dismiss.isVisible() && dismiss.isEnabled()) dismiss.doClick(0);
                else if (canCancel) cancel.doClick(0);
              }
            });
  }

  private static void bind(JButton button, String id, java.util.function.Consumer<String> run) {
    button.setActionCommand(id);
    button.putClientProperty("studio.actionId", id);
    button.addActionListener(event -> {
      if (unavailable(button) == null) run.accept(event.getActionCommand());
    });
  }

  private static String unavailable(JButton button) {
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

  public String finishLabel() {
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
    back.setVisible(!pickLevel && session.placement() != null);
    backWhy.setVisible(false);
    finishWhy.setVisible(false);
    if (!pickLevel) {
      var draft = session.hostDraft();
      String label =
          draft != null
              ? draft.finishLabel()
              : workerResult == null || workerResult.isBlank()
                  ? session.writesDesign() ? "Save edit" : "Keep drawing"
                  : workerResult;
      if (session.footprintLevelStep()
          && (!measurementState.visible()
              || measurementState.dimension() == MeasurementModel.Dimension.LEVEL)) {
        var level = session.footprintLevelText();
        if (level != null)
          label +=
              " at level "
                  + level
                  + (defaultLevel
                      ? " (default)"
                      : session.usesGroundFootprintLevel() ? " (ground)" : "");
      }
      finish.putClientProperty("studio.fullLabel", label);
      if (!label.equals(finish.getText())) finish.setText(label);
      String reason = session.unavailableReason("commit");
      if (reason == null && measurementState.visible()) {
        if (measurementState.error() != null) reason = measurementState.error();
        else if (measurementState.dimension() == MeasurementModel.Dimension.WIDTH
            || measurementState.dimension() == MeasurementModel.Dimension.LENGTH)
          reason = "Set the remaining dimensions first.";
      }
      buttonState(finish, "tools.commit", "Enter", reason);
      showReason(finishWhy, unavailable(finish), "");
      if (session.writesDesign())
        finish.setToolTipText(finish.getToolTipText() + " " + WRITES_DESIGN);
      finish.getAccessibleContext().setAccessibleDescription(finish.getToolTipText());
      buttonState(back, "tools.draw-remove", "Backspace", session.backReason());
      if (!session.drawing().isEmpty()) showReason(backWhy, unavailable(back), "");
    }
    buttonState(cancel, "tools.cancel", "Esc", session.unavailableReason("cancel"));
  }

  private void showReason(JLabel label, String reason, String prefix) {
    label.setText(reason == null ? "" : prefix + reason);
    label.setToolTipText(reason);
    label.setVisible(reason != null);
  }

  private void showReason(JTextArea area, String reason, String prefix) {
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
    var layout = (BorderLayout) footer.getLayout();
    String constraint = shared ? BorderLayout.LINE_START : BorderLayout.NORTH;
    if (measurementControl.getParent() == footer
        && constraint.equals(layout.getConstraints(measurementControl))) return;
    Container parent = measurementControl.getParent();
    if (parent != null) parent.remove(measurementControl);
    footer.add(measurementControl, constraint);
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

  private String unavailableReason(String id, String fallback) {
    return refusal == null ? fallback : refusal.apply(id);
  }

  private void buttonState(JButton button, String id, String key, String reason) {
    button.setActionCommand(id);
    button.putClientProperty("studio.actionId", id);
    String unavailable = unavailableReason(id, reason);
    button.putClientProperty("studio.unavailableReason", unavailable);
    button.setFocusable(true);
    button.setEnabled(unavailable == null);
    button.putClientProperty(
        FlatClientProperties.STYLE_CLASS,
        button != finish ? null : unavailable == null ? "primary" : "secondary");
    StudioTheme.fg(
        button,
        unavailable != null ? "text-disabled" : button == finish ? "on-accent" : "text-primary");
    button.setToolTipText(
        button.getText() + " (" + key + ")" + (unavailable == null ? "" : ". " + unavailable));
    button.getAccessibleContext().setAccessibleDescription(button.getToolTipText());
  }

  public void pointerLevel(Long level) {
    if (!standaloneLevelPick) return;
    getAccessibleContext()
        .setAccessibleDescription(
            (error.isVisible() ? error.getText() + " " : "")
                + instruction.getText()
                + (level == null ? ". Esc cancels." : ". Y " + level + ". Esc cancels."));
  }

  public void externalNotice(ToolSession.Notice next) {
    externalNotice = next;
  }

  private void noticeControls(ToolSession session, ToolSession.Notice notice) {
    String action = notice == null ? null : notice.actionId();
    String label =
        switch (action == null ? "" : action) {
          case "tools.retry-drawing", "tools.retry-list" -> "Retry";
          case "tools.coordinates" -> "Move tool point with coordinates…";
          case "tools.open-design-file" -> "Open design file";
          case "tools.cancel-job" -> "Cancel tool job";
          case "go.element" -> "Go to element…";
          default -> null;
        };
    String reason = label == null || refusal == null ? null : refusal.apply(action);
    nextStep.setVisible(label != null && reason == null);
    if (nextStep.isVisible()) {
      nextStep.setActionCommand(action);
      nextStep.putClientProperty("studio.actionId", action);
      nextStep.setText(label);
    }
    details.setVisible(
        notice != null
            && notice.details() != null
            && (refusal == null || refusal.apply("tools.notice-details") == null));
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
    var layout = (BorderLayout) getLayout();
    if (next) {
      copy.remove(summary);
      copy.remove(keys);
      footer.remove(measurementControl);
      footer.remove(buttons);
      actions.add(measurementControl);
      actions.add(buttons);
      compactBand.add(summary);
      compactBand.add(keys);
      compactBand.add(actions);
      remove(copy);
      remove(trailing);
      add(compactBand, BorderLayout.CENTER);
    } else {
      compactBand.remove(summary);
      compactBand.remove(keys);
      compactBand.remove(actions);
      actions.remove(measurementControl);
      actions.remove(buttons);
      copy.add(summary, BorderLayout.CENTER);
      copy.add(keys, BorderLayout.LINE_END);
      footer.add(measurementControl, BorderLayout.NORTH);
      footer.add(buttons, BorderLayout.LINE_END);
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
    finish.setFont(next ? StudioTheme.font("ui-small") : UIManager.getFont("Button.font"));
    heading.setVisible(next);
    step.setVisible(!next);
    revalidate();
  }

  public void onChangeHeight(Runnable run) {
    changeHeight.addActionListener(event -> run.run());
  }

  public void update(ToolSession session, boolean appendingPoints, boolean side) {
    var notice = session.notice() == null ? externalNotice : session.notice();
    drawing = session.placement() != null && pickEditor == null;
    if (!drawing) throughPointer(null);
    instruction.setVisible(false);
    standaloneLevelPick = false;
    if (pickEditor != null) {
      compact(false);
      setVisible(true);
      trailing.setVisible(false);
      changeHeight.setVisible(false);
      footer.setVisible(true);
      buttons.setVisible(true);
      finish.setVisible(true);
      back.setVisible(true);
      finish.setText("Preview selection");
      buttonState(finish, "tools.pick", "Enter", null);
      buttonState(back, "tools.draw-remove", "Backspace", null);
      buttonState(cancel, "tools.cancel", "Esc", null);
      noticeControls(session, notice);
      copy(
          "Pick elements for this tool.",
          "Select an element in the preview or Site, then add it.",
          notice == null ? null : notice.text());
      return;
    }
    var placement = session.placement();
    var draft = session.hostDraft();
    boolean pickLevel = draft != null && draft.pickLevel();
    boolean offerHeight = session.hasRedrawHeightOffer();
    compact(placement != null);
    defaultLevel = session.footprintLevelStep() && session.usesDefaultFootprintLevel();
    setVisible(
        placement != null
            || session.tool() != null
            || session.drawingError() != null
            || notice != null
            || offerHeight);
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
    if (notice != null && placement == null && session.tool() == null) {
      copy(notice.text(), dismiss.isVisible() ? "Esc dismisses the notice" : "", null);
      return;
    }
    String title = name(session);
    String progress = session.drawingProgress(title);
    if (progress != null && !pickLevel) {
      compact(false);
      finish.setVisible(false);
      back.setVisible(false);
      cancel.setVisible(session.unavailableReason("cancel") == null);
      copy(progress, cancel.isVisible() ? "Esc cancels" : "", null);
      return;
    }
    if (placement instanceof ToolClient.Box) {
      updateBox(session, side);
      return;
    }
    int count = session.drawing().size();
    String next;
    if (session.tool() == null && placement == null) next = session.drawingError();
    else if (placement == null) next = session.message();
    else if (pickLevel) {
      String range = session.checkingLevelRange() ? CHECKING_LEVELS : session.levelRangeText();
      next =
          session.busy()
              ? "Setting the level."
              : join(
                  range == null ? "" : range,
                  side ? sidePickInstruction(draft.instructions()) : PICK_LEVEL);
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
    String hints =
        pickLevel
            ? "Esc cancels"
            : placement == null
                ? session.tool() == null
                    ? "Esc dismisses the notice"
                    : "Enter finishes · Esc cancels"
                : keyHints(count != 0, count < placement.max() ? "Type X, Y, Z" : "");
    if (appendingPoints) {
      var existing = draft.ghost();
      if (count == 0 && !existing.isEmpty()) {
        var last = existing.getLast();
        title = "Add point after " + last.x() + ", " + last.y() + ", " + last.z();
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
      String stepTitle =
          pickLevel
              ? "Set level"
              : count < placement.min()
                  ? step(count + 1, placement.min(), count == 0 ? "First point" : "Next point")
                  : ((ToolClient.Sequence) placement).closed()
                      ? "Close outline"
                      : "Add another point";
      compactCopy(stepTitle, title, join(next, hints), session.drawingError());
      standaloneLevelPick = pickLevel && !session.busy();
      if (standaloneLevelPick) showInstruction(next);
    }
  }

  private static String sidePickInstruction(String level) {
    return "Click the height to set the " + level.toLowerCase(Locale.ROOT);
  }

  private void updateBox(ToolSession session, boolean side) {
    var points = session.drawing();
    var draft = session.hostDraft();
    boolean firstCorner = points.isEmpty();
    boolean measuringSize =
        measurementState.visible()
            && (measurementState.dimension() == MeasurementModel.Dimension.WIDTH
                || measurementState.dimension() == MeasurementModel.Dimension.LENGTH);
    String failure =
        measurementState.error() == null ? session.drawingError() : measurementState.error();
    String heading;
    String directions;
    String facts = "";
    if (session.redrawingBox()) {
      heading = step(firstCorner ? 1 : 2, 2, firstCorner ? "First corner" : "Opposite corner");
      directions =
          points.size() == 2
              ? ""
              : firstCorner
                  ? session.drawingFootprint()
                      ? "Click the ground or type X and Z."
                      : "Click a corner or type X, Y, and Z."
                  : "Move the pointer or type a size.";
      if (!session.drawingFootprint())
        facts = boxLevels(draft.ghost().getFirst().y(), draft.ghost().getLast().y()) + " kept";
      if (!draft.instructions().isEmpty() && firstCorner) directions += " " + draft.instructions();
    } else if (session.footprintLevelStep()
        && (!measurementState.visible()
            || measurementState.dimension() == MeasurementModel.Dimension.LEVEL)) {
      var level = session.footprintLevel().name().toLowerCase(Locale.ROOT);
      directions =
          side
              ? sidePickInstruction(level)
              : "Click ground to set the " + level + ", or switch to Side for an exact height";
      compactCopy(
          step(3, 3, "Pick " + level),
          name(session) + (defaultLevel ? " · default " + session.footprintLevelText() : ""),
          join(
              session.levelRangeText() == null ? "" : session.levelRangeText(),
              directions,
              measurementHints()),
          failure);
      if (session.needsFootprintLevelPick()) showInstruction(directions);
      return;
    } else if (measuringSize || !session.heightStep()) {
      int total = session.drawingFootprint() && session.footprintLevel() == null ? 2 : 3;
      heading = step(firstCorner ? 1 : 2, total, firstCorner ? "First corner" : "Opposite corner");
      directions =
          measuringSize
              ? "Move the pointer or type the "
                  + measurementState.label().toLowerCase(Locale.ROOT)
                  + "."
              : firstCorner
                  ? session.drawingFootprint()
                      ? "Click the ground or type X and Z."
                      : "Click a corner or type X, Y, and Z."
                  : "Move the pointer or type a size.";
    } else {
      var name = name(session);
      var title = session.heightOnly() ? name : step(3, 3, "Change height");
      var suffix = session.heightOnly() ? "" : name;
      long first = points.getFirst().y(), last = points.getLast().y();
      facts = boxLevels(Math.min(first, last), Math.max(first, last));
      directions = session.adjustableHeight() ? "Drag up or down, or type a height." : "";
      compactCopy(title, suffix, join(facts, directions, measurementHints()), failure);
      return;
    }
    String hints =
        measurementHints().isEmpty()
            ? keyHints(
                session.backReason() == null,
                points.size() >= session.placement().max()
                    ? ""
                    : session.drawingFootprint() ? "Type X, Z" : "Type X, Y, Z")
            : measurementHints();
    compactCopy(heading, name(session), join(directions, facts, hints), failure);
  }

  private String measurementHints() {
    return measurementState.visible()
            && (measurementState.dimension() == MeasurementModel.Dimension.WIDTH
                || measurementState.dimension() == MeasurementModel.Dimension.LENGTH
                || measurementState.dimension() == MeasurementModel.Dimension.HEIGHT
                || measurementState.dimension() == MeasurementModel.Dimension.LEVEL)
        ? "Enter accepts · Esc clears"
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

  private void compactCopy(String title, String suffix, String hints, String failure) {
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

  private void copy(String instructions, String hints, String failure) {
    if (!compact && !instructions.equals(step.getText())) step.setText(instructions);
    render(instructions, hints, failure);
  }

  private void render(String name, String guidance, String failure) {
    var sentence = new StringBuilder();
    var keyHints = new StringBuilder();
    for (var line : guidance.split("\\n")) {
      String text = line.trim();
      if (text.isEmpty()) continue;
      boolean keyboard =
          text.startsWith("Enter")
              || text.startsWith("Backspace")
              || text.startsWith("Esc")
              || text.startsWith("Tab")
              || text.contains("(Esc)");
      var destination = keyboard ? keyHints : sentence;
      if (!destination.isEmpty()) destination.append('\n');
      destination.append(text);
    }
    instruction.setText(sentence.toString());
    instruction.setVisible(!sentence.isEmpty());
    keys.setText(keyHints.toString());
    keys.setToolTipText(keyHints.toString());
    keys.setVisible(!keyHints.isEmpty());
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

  private void stackButtons(boolean stacked) {
    var layout = (GridBagLayout) buttons.getLayout();
    int gap = StudioTheme.px("space-2");
    layout.setConstraints(back, buttonCell(0, 0, 0, 0));
    int cancelColumn = 1;
    if (backWhy.isVisible()) {
      layout.setConstraints(backWhy, buttonCell(1, 0, gap, 0));
      cancelColumn++;
    }
    layout.setConstraints(cancel, buttonCell(cancelColumn, 0, gap, 0));
    if (stacked) {
      int finishColumn = 0;
      if (finishWhy.isVisible()) {
        layout.setConstraints(finishWhy, buttonCell(0, 1, 0, gap));
        finishColumn++;
      }
      layout.setConstraints(finish, buttonCell(finishColumn, 1, finishColumn == 0 ? 0 : gap, gap));
    } else {
      int finishColumn = cancelColumn + 1;
      if (finishWhy.isVisible()) {
        layout.setConstraints(finishWhy, buttonCell(finishColumn, 0, gap, 0));
        finishColumn++;
      }
      layout.setConstraints(finish, buttonCell(finishColumn, 0, gap, 0));
    }
    buttons.invalidate();
  }

  private static void wrapReason(JTextArea area, String text, int width) {
    area.setText(text == null ? "" : text);
    area.setPreferredSize(null);
    if (text == null || text.isEmpty()) return;
    int constrained = Math.max(1, Math.min(width, preferredTextWidth(area)));
    area.setSize(constrained, Short.MAX_VALUE);
    int height = area.getPreferredSize().height;
    area.setPreferredSize(new Dimension(constrained, height));
    area.setSize(constrained, height);
  }

  private static int preferredTextWidth(JTextArea area) {
    var metrics = area.getFontMetrics(area.getFont());
    int width = 0;
    for (var line : area.getText().split("\\n")) width = Math.max(width, metrics.stringWidth(line));
    var insets = area.getInsets();
    return width + insets.left + insets.right;
  }

  private static String compactKeys(String fullKeys) {
    return fullKeys
        .replace(" accepts", "")
        .replace(" clears", "")
        .replace("Backspace · ", "")
        .replace(" · Backspace", "")
        .replace(" · Type X, Y, Z", "")
        .replace(" · Type X, Z", "");
  }

  public Dimension fit(int available) {
    if (compact) return fitCompact(available);
    var insets = getInsets();
    int width = Math.max(1, available - insets.left - insets.right);
    var layout = (BorderLayout) getLayout();
    var copyLayout = (BorderLayout) copy.getLayout();
    var footerLayout = (BorderLayout) footer.getLayout();
    int minimumTextWidth = StudioTheme.px("inspector-label-max-width");
    if (buttons.isVisible() && finish.isVisible()) {
      finish.setPreferredSize(null);
      wrapReason(finishWhy, finishWhy.getToolTipText(), width);
      stackButtons(false);
    }
    int buttonWidth = buttons.isVisible() ? buttons.getPreferredSize().width : 0;
    int fieldWidth =
        measurementControl.isVisible() ? measurementControl.getPreferredSize().width : 0;
    boolean shareMeasurementRow =
        fieldWidth > 0
            && buttons.isVisible()
            && fieldWidth + footerLayout.getHgap() + buttonWidth <= width;
    int footerWidth = buttonWidth;
    if (fieldWidth > 0)
      footerWidth =
          shareMeasurementRow
              ? fieldWidth + footerLayout.getHgap() + buttonWidth
              : Math.max(fieldWidth, buttonWidth);
    int naturalKeyWidth = keys.isVisible() ? preferredTextWidth(keys) : 0;
    int keyWidth =
        keys.isVisible()
            ? Math.min(
                naturalKeyWidth, Math.max(1, width - minimumTextWidth - copyLayout.getHgap()))
            : 0;
    int minimumCopyWidth =
        minimumTextWidth + (keys.isVisible() ? keyWidth + copyLayout.getHgap() : 0);
    boolean inline =
        compact
            && buttons.isVisible()
            && !trailing.isVisible()
            && minimumCopyWidth + layout.getHgap() + footerWidth <= width;
    int actionWidth = inline ? shareMeasurementRow ? buttonWidth : footerWidth : width;
    if (buttons.isVisible() && finish.isVisible()) {
      if (backWhy.isVisible() && buttonWidth > actionWidth) backWhy.setVisible(false);
      int gap = StudioTheme.px("space-2");
      int backWidth = back.isVisible() ? back.getPreferredSize().width : 0;
      int cancelWidth = cancel.isVisible() ? cancel.getPreferredSize().width : 0;
      int finishWidth = finish.getPreferredSize().width;
      int backReasonWidth = backWhy.isVisible() ? backWhy.getPreferredSize().width : 0;
      int finishReasonWidth = finishWhy.isVisible() ? finishWhy.getPreferredSize().width : 0;
      int unstackedWidth =
          backWidth
              + backReasonWidth
              + cancelWidth
              + finishReasonWidth
              + finishWidth
              + gap
                  * ((back.isVisible() ? 1 : 0)
                      + (backWhy.isVisible() ? 1 : 0)
                      + (cancel.isVisible() ? 1 : 0)
                      + (finishWhy.isVisible() ? 1 : 0));
      int reasonCapacity =
          actionWidth
              - backWidth
              - backReasonWidth
              - cancelWidth
              - finishWidth
              - gap
                  * ((back.isVisible() ? 1 : 0)
                      + (backWhy.isVisible() ? 1 : 0)
                      + (cancel.isVisible() ? 1 : 0)
                      + 1);
      boolean wrapButtons =
          unstackedWidth > actionWidth
              || finishWhy.isVisible() && reasonCapacity < 2 * StudioTheme.px("control-height");
      if (wrapButtons && backWhy.isVisible()) {
        int backRowWidth =
            backWidth
                + backReasonWidth
                + cancelWidth
                + gap * ((back.isVisible() ? 1 : 0) + (backWhy.isVisible() ? 1 : 0));
        if (backRowWidth > actionWidth) backWhy.setVisible(false);
      }
      if (wrapButtons)
        reasonCapacity = actionWidth - finishWidth - (finishWhy.isVisible() ? gap : 0);
      wrapReason(finishWhy, finishWhy.getToolTipText(), Math.max(1, reasonCapacity));
      stackButtons(wrapButtons);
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
    placeMeasurement(shareMeasurementRow);
    placeFooter(inline);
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

  private Dimension fitCompact(int available) {
    var insets = getInsets();
    int width = Math.max(1, available - insets.left - insets.right);
    int gap = StudioTheme.px("space-16");
    int buttonGap = StudioTheme.px("space-8");
    int fieldWidth =
        measurementControl.isVisible() ? measurementControl.getPreferredSize().width : 0;
    int actionGap = StudioTheme.px("space-8");
    int maxButtons = Math.max(1, width - fieldWidth - (fieldWidth == 0 ? 0 : 3 * actionGap));
    if (buttons.isVisible() && finish.isVisible()) {
      finish.setPreferredSize(null);
      if (finish.getClientProperty("studio.fullLabel") instanceof String label)
        finish.setText(label);
      if (finishWhy.isVisible()) wrapReason(finishWhy, finishWhy.getToolTipText(), maxButtons);
      stackButtons(false);
      int backWidth = back.isVisible() ? back.getPreferredSize().width : 0;
      int cancelWidth = cancel.isVisible() ? cancel.getPreferredSize().width : 0;
      int finishWidth = finish.getPreferredSize().width;
      int backReasonWidth = backWhy.isVisible() ? backWhy.getPreferredSize().width : 0;
      if (backWhy.isVisible()
          && backWidth + backReasonWidth + cancelWidth + 2 * buttonGap > maxButtons) {
        backWhy.setVisible(false);
        backReasonWidth = 0;
      }
      boolean stackedFinish = finishWhy.isVisible();
      if (finishWhy.isVisible()) {
        int reasonWidth = Math.max(1, maxButtons - finishWidth - buttonGap);
        wrapReason(finishWhy, finishWhy.getToolTipText(), reasonWidth);
      } else {
        int unstackedWidth =
            backWidth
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
      stackButtons(stackedFinish);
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

    String fullKeys = keys.getToolTipText();
    keys.setVisible(fullKeys != null && !fullKeys.isEmpty());
    if (keys.isVisible()) keys.setText(compactKeys(fullKeys));
    int keyWidth = keys.isVisible() ? preferredTextWidth(keys) : 0;
    int stepMinimum =
        fieldWidth > 0
            ? Math.min(fieldWidth, width)
            : StudioTheme.px("inspector-label-max-width") + StudioTheme.px("space-32");
    int groupGap = keys.isVisible() && actionWidth > 0 ? 2 * gap : gap;
    if (keys.isVisible() && stepMinimum + keyWidth + actionWidth + groupGap > width) {
      keys.setVisible(false);
      keyWidth = 0;
    }
    int groupCount = 1 + (keys.isVisible() ? 1 : 0) + (actionWidth > 0 ? 1 : 0);
    int inlineWidth = width - keyWidth - actionWidth - Math.max(0, groupCount - 1) * gap;
    int stepWidth =
        inlineWidth >= stepMinimum
            ? inlineWidth
            : actionWidth > 0 && width - actionWidth - gap >= stepMinimum
                ? width - actionWidth - gap
                : width;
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
    if (keys.isVisible()) {
      var metrics = keys.getFontMetrics(keys.getFont());
      keys.setPreferredSize(new Dimension(keyWidth, metrics.getHeight()));
      keys.setSize(keyWidth, metrics.getHeight());
    }
    var bandSize = compactBand.preferredSizeAt(width);
    var typed = pickEditor == null ? coordinateField : pickEditor;
    footer.setVisible(recovery.isVisible() || typed != null && typed.isVisible());
    int height = insets.top + insets.bottom + bandSize.height;
    if (footer.isVisible() && footer.getPreferredSize().height > 0)
      height += ((BorderLayout) getLayout()).getVgap() + footer.getPreferredSize().height;
    return new Dimension(width + insets.left + insets.right, height);
  }
}
