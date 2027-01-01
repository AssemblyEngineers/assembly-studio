package org.assemblyengine.studio.workspace.drawing;

import com.formdev.flatlaf.FlatClientProperties;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.event.ActionEvent;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import javax.swing.AbstractAction;
import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.tools.ToolSession;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.jspecify.annotations.Nullable;

/// The next point or an edit to a placed point can be typed without leaving the canvas.
final class ToolDrawingEditor extends JTextField {
  private static final String EDIT_HINT = "Use 1 Y 7, move 1 4 7 0, insert 1 4 7 0 or remove 1.";
  private final ToolSession session;
  private final Runnable focusCanvas;
  private final Runnable inputChanged;
  private final Prose validation = Prose.small("", "danger-text");
  private final JButton place = Buttons.secondary("Place point", Buttons.Height.COMPACT);
  private final JPanel entry =
      new StudioPanel(new BorderLayout(StudioTheme.px("space-4"), StudioTheme.px("space-2"))) {
        @Override
        public Dimension getPreferredSize() {
          validation.setWidthHint(getWidth());
          return super.getPreferredSize();
        }
      };

  ToolDrawingEditor(
      ToolSession session, ActionContext context, Runnable focusCanvas, Runnable inputChanged) {
    this.session = session;
    this.focusCanvas = focusCanvas;
    this.inputChanged = inputChanged;
    setFont(StudioTheme.font("numeric"));
    entry.setOpaque(false);
    entry.add(this, BorderLayout.CENTER);
    entry.add(place, BorderLayout.LINE_END);
    entry.add(validation, BorderLayout.SOUTH);
    entry.setVisible(false);
    validation.setVisible(false);
    validation.setFocusable(false);
    place.addActionListener(e -> MenuBars.dispatch(context, e.getActionCommand()));
    addActionListener(e -> MenuBars.dispatch(context, place.getActionCommand()));
    getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent event) {
                validateCoordinates();
              }

              @Override
              public void removeUpdate(DocumentEvent event) {
                validateCoordinates();
              }

              @Override
              public void changedUpdate(DocumentEvent event) {}
            });
    bindKeys(context);
  }

  private void bindKeys(ActionContext context) {
    place.getInputMap().put(KeyStroke.getKeyStroke("ENTER"), "pressed");
    place.getInputMap().put(KeyStroke.getKeyStroke("released ENTER"), "released");
    var back = KeyStroke.getKeyStroke("BACK_SPACE");
    var editText = getActionMap().get(getInputMap().get(back));
    getInputMap().put(back, "tools.draw-remove");
    getActionMap()
        .put(
            "tools.draw-remove",
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent e) {
                if (getText().isEmpty()) MenuBars.dispatch(context, "tools.draw-remove");
                else editText.actionPerformed(e);
              }
            });
    var escape =
        new AbstractAction() {
          @Override
          public boolean isEnabled() {
            return !getText().isEmpty();
          }

          @Override
          public void actionPerformed(ActionEvent e) {
            close();
            focusCanvas.run();
          }
        };
    for (var control : List.of(this, place)) {
      control.getInputMap().put(KeyStroke.getKeyStroke("ESCAPE"), "revertDrawingInput");
      control.getActionMap().put("revertDrawingInput", escape);
    }
  }

  JPanel component() {
    return entry;
  }

  boolean isOpen() {
    return entry.isVisible();
  }

  @Nullable String finishRefusal() {
    if (!isOpen() || getText().isBlank()) return null;
    return "Submit the typed value or clear the field first.";
  }

  boolean matchesStep() {
    return !isOpen() || submitId().equals(editingHeight() ? "tools.draw-height" : "tools.draw-add");
  }

  String submitId() {
    return place.getActionCommand();
  }

  @Nullable String submitLabel(String id) {
    return isOpen() && id.equals(submitId()) ? place.getText() : null;
  }

  void close() {
    if (!entry.isVisible()) return;
    entry.setVisible(false);
    setText("");
    showFailure(null);
  }

  void open(String initial) {
    if (isOpen()) {
      if (!initial.isEmpty()) replaceSelection(initial);
      return;
    }
    boolean height = editingHeight();
    var draft = session.hostDraft();
    var footprintLevel = session.footprintLevel();
    place.setText(
        session.footprintLevelStep()
            // The step exists only for a kind that declares a level.
            ? "Set " + Objects.requireNonNull(footprintLevel).name().toLowerCase(Locale.ROOT)
            : draft != null && draft.pickLevel()
                ? "Set " + draft.instructions().toLowerCase(Locale.ROOT)
                : height ? "Set height" : "Place point");
    place.setActionCommand(height ? "tools.draw-height" : "tools.draw-add");
    place.putClientProperty("studio.actionId", place.getActionCommand());
    place.setToolTipText(place.getText() + " (Enter in the field)");
    if (session.previewsSequence() && !session.drawing().isEmpty()) {
      setToolTipText(EDIT_HINT);
      place.setText("Apply");
    } else setToolTipText(null);
    putClientProperty(
        FlatClientProperties.PLACEHOLDER_TEXT,
        height ? "Y" : session.drawingFootprint() ? "X, Z" : "X, Y, Z");
    getAccessibleContext()
        .setAccessibleName(
            height
                ? "Y in blocks"
                : session.drawingFootprint()
                    ? "Drawing point X, Z in blocks"
                    : "Drawing point X, Y, Z in blocks");
    setText(initial);
    setCaretPosition(getDocument().getLength());
    entry.setVisible(true);
    validateCoordinates();
  }

  void addPoint() {
    try {
      if (session.previewsSequence() && editPoint()) return;
      var point = coordinates();
      var reason = boundsError(point);
      if (reason != null) {
        showFailure(reason);
        selectAll();
        return;
      }
      if (session.heightStep()) session.setHeight(point.y(), false);
      else session.addTypedCell(point);
      if (session.drawingError() != null) {
        selectAll();
        return;
      }
      close();
    } catch (NumberFormatException | ArithmeticException invalid) {
      showFailure(
          editingHeight()
              ? "Enter a whole number for Y within the coordinate range."
              : session.drawingFootprint()
                  ? "Enter whole numbers for X and Z within the coordinate range."
                  : "Enter whole numbers for X, Y and Z within the coordinate range.");
      selectAll();
    }
  }

  private boolean editPoint() {
    var parts = getText().strip().split("[\\s,]+", -1);
    if (parts.length < 2) return false;
    String verb = parts[0].toLowerCase(Locale.ROOT);
    boolean height = parts[1].equalsIgnoreCase("y");
    if (!height && !List.of("move", "insert", "remove").contains(verb)) return false;
    int index = Integer.parseInt(parts[height ? 0 : 1]) - 1;
    if (index < 0 || index >= session.drawing().size()) {
      showFailure("Choose a point from 1 to " + session.drawing().size() + ".");
      return true;
    }
    if (height && parts.length == 3) {
      changeHeight(index, cell(parts[2]));
    } else if (verb.equals("remove") && parts.length == 2) {
      session.removeDraftPoint(index);
      close();
    } else if (parts.length == 5 && (verb.equals("move") || verb.equals("insert"))) {
      changePosition(index, parts, verb.equals("insert"));
    } else showFailure(EDIT_HINT);
    return true;
  }

  private void changeHeight(int index, long y) {
    var reason = session.typedHeightError(y);
    if (reason != null) {
      showFailure(reason);
      return;
    }
    session.choosePointHeight(index, y);
    close();
  }

  private void changePosition(int index, String[] parts, boolean insert) {
    var point = new Point(cell(parts[2]), cell(parts[3]), cell(parts[4]));
    var reason = session.typedPointError(point);
    // Only a sequence that previews reaches this edit.
    if (insert && session.drawing().size() >= Objects.requireNonNull(session.placement()).max())
      reason = "Remove a point before inserting another.";
    if (reason != null) {
      showFailure(reason);
      return;
    }
    if (insert) session.insertDraftPoint(index, point);
    else session.moveDraftPoint(index, point);
    close();
  }

  boolean editingHeight() {
    return session.heightStep()
        || session.footprintLevelStep()
        || session.hostDraft() != null && session.hostDraft().pickLevel();
  }

  private Point coordinates() {
    String[] parts = getText().strip().split("[\\s,]+", -1);
    if (editingHeight() && parts.length == 1) {
      long y = session.heightStep() ? cell(parts[0]) : Long.parseLong(parts[0]);
      return new Point(0, y, 0);
    }
    if (!editingHeight() && session.drawingFootprint()) {
      if (parts.length != 2) throw new NumberFormatException();
      return new Point(cell(parts[0]), 0, cell(parts[1]));
    }
    if (editingHeight() || parts.length != 3) throw new NumberFormatException();
    return new Point(cell(parts[0]), cell(parts[1]), cell(parts[2]));
  }

  private @Nullable String boundsError(Point point) {
    return editingHeight() ? session.typedHeightError(point.y()) : session.typedPointError(point);
  }

  private void validateCoordinates() {
    if (!isOpen()) return;
    @Nullable String reason = null;
    try {
      reason = boundsError(coordinates());
    } catch (NumberFormatException | ArithmeticException incomplete) {
      // Do not warn about a partly typed coordinate until the builder submits it.
    }
    showFailure(reason);
  }

  private void showFailure(@Nullable String reason) {
    validation.setText(reason);
    validation.getAccessibleContext().setAccessibleName(reason);
    validation.setVisible(reason != null);
    getAccessibleContext().setAccessibleDescription(reason);
    inputChanged.run();
  }

  private static long cell(String text) {
    var n = new BigDecimal(text);
    if (n.abs().compareTo(BigDecimal.valueOf(5, 1)) < 0) return 0;
    if (n.abs().compareTo(BigDecimal.valueOf(Long.MAX_VALUE).add(BigDecimal.valueOf(2))) > 0)
      throw new ArithmeticException();
    return n.setScale(0, n.signum() < 0 ? RoundingMode.HALF_DOWN : RoundingMode.HALF_UP)
        .longValueExact();
  }
}
