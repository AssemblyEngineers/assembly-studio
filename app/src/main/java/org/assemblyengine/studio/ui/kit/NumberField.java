package org.assemblyengine.studio.ui.kit;

import java.awt.BorderLayout;
import java.awt.Cursor;
import java.awt.Graphics;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.math.BigInteger;
import java.util.function.LongConsumer;
import java.util.function.LongFunction;
import javax.swing.AbstractAction;
import javax.swing.JComponent;
import javax.swing.JFormattedTextField;
import javax.swing.JLabel;
import javax.swing.KeyStroke;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.serve.ExactNumber;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Tokens;
import org.assemblyengine.studio.ui.StudioPanel;

/// A whole-number editor. The owner accepts a submitted value with setValue, or reports a refusal.
public final class NumberField extends StudioPanel {
  private final JFormattedTextField input = new JFormattedTextField();
  private final JLabel unit = new JLabel();
  private final Timer timer;
  private LongConsumer commit = value -> {};
  private Runnable emptyCommit;
  private long accepted;
  private String acceptedRatio;
  private java.util.function.Consumer<String> ratioCommit = value -> {};
  private Ratio ratioMinimum;
  private Ratio ratioMaximum;
  private Ratio scrubRatio;
  private Long minimum;
  private Long maximum;
  private LongFunction<String> rangeRefusal;
  private boolean mixed;
  private boolean unset;
  private boolean pending;
  private boolean hover;
  private boolean scrubbing;
  private int startX;
  private long startValue;
  private String invalid;
  private String sourceDescription;
  private boolean commitOnFocusLost = true;
  private boolean selectOnFocus;
  private boolean updatingText;
  private boolean editing;
  private String submittedText;
  private Runnable cancelPendingSave;
  private Runnable changed = () -> {};

  public NumberField(String name, long value, String suffix) {
    super(new BorderLayout());
    setOpaque(false);
    accepted = value;
    input.setText(Long.toString(value));
    input.setColumns(5);
    input.setFont(StudioTheme.font("numeric"));
    input.getAccessibleContext().setAccessibleName(name);
    unit.setText(suffix == null ? "" : suffix);
    unit.setFont(StudioTheme.font("ui-small"));
    unit.setBorder(
        javax.swing.BorderFactory.createEmptyBorder(
            0, StudioTheme.px("space-4"), 0, StudioTheme.px("space-6")));
    StudioTheme.fg(unit, "text-secondary");
    add(input, BorderLayout.CENTER);
    if (!unit.getText().isEmpty()) input.putClientProperty("JTextField.trailingComponent", unit);
    installEditingKeys();
    watchFocus();
    watchDraft();
    input.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseEntered(MouseEvent e) {
            hover = true;
            repaint();
          }

          @Override
          public void mouseExited(MouseEvent e) {
            hover = false;
            repaint();
          }
        });
    timer = new Timer(Math.max(1, Tokens.get().millis("motion-loop") / 30), e -> repaint());
    updateDescription();
  }

  private void installEditingKeys() {
    input.addActionListener(e -> commit());
    bind("ESCAPE", "restore", this::restoreOrCancel);
    bind("UP", "stepUp", () -> step(1));
    bind("DOWN", "stepDown", () -> step(-1));
    bind("shift UP", "stepUpFour", () -> step(4));
    bind("shift DOWN", "stepDownFour", () -> step(-4));
  }

  private void restoreOrCancel() {
    // With newer text in the field, Escape restores the submitted draft before it can cancel it.
    if (pending
        && submittedText != null
        && input.getText().equals(submittedText)
        && cancelPendingSave != null) cancelPendingSave.run();
    else restore();
  }

  private void watchFocus() {
    input.addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusLost(FocusEvent e) {
            if (!e.isTemporary()
                && commitOnFocusLost
                && !pending
                && !input.getText().equals(acceptedText())) commit();
            repaint();
          }

          @Override
          public void focusGained(FocusEvent e) {
            if (selectOnFocus && !editing) input.selectAll();
            repaint();
          }
        });
  }

  private void watchDraft() {
    input
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              public void insertUpdate(DocumentEvent e) {
                update();
              }

              public void removeUpdate(DocumentEvent e) {
                update();
              }

              public void changedUpdate(DocumentEvent e) {
                update();
              }

              private void update() {
                if (!updatingText) {
                  editing = true;
                  firePropertyChange("kit.edit", false, true);
                  changed.run();
                }
                repaint();
              }
            });
  }

  public void commitOnFocusLost(boolean value) {
    commitOnFocusLost = value;
  }

  public void selectOnFocus(boolean value) {
    selectOnFocus = value;
  }

  /// Updates the visible edit without changing the accepted value or notifying an owner.
  public void setDraftText(String text) {
    if (!input.getText().equals(text)) setInputText(text);
    editing = true;
    submittedText = null;
    repaint();
  }

  public void setDraftInvalidMessage(String message) {
    setInvalidMessage(message);
  }

  public void setDraftValue(long value) {
    setValue(value);
  }

  /// A rise/run editor. Arrow and scrub steps adjust the rise by one while preserving the run.
  public static NumberField ratio(String name, String value, String unit) {
    String suffix = "blocks per block".equals(unit) ? "rise/run" : unit;
    var field = new NumberField(name, 0, suffix);
    field.setRatio(value);
    return field;
  }

  public void onRatioCommit(java.util.function.Consumer<String> listener) {
    ratioCommit = listener;
  }

  public String ratioValue() {
    return acceptedRatio;
  }

  public void setRatio(String value) {
    parseRatio(value);
    acceptedRatio = value.strip();
    unset = false;
    editing = false;
    submittedText = null;
    mixed = false;
    input.putClientProperty("JTextField.placeholderText", null);
    setInputText(acceptedRatio);
    setInvalidMessage(null);
    firePropertyChange("kit.accepted", false, true);
  }

  public void setRatioRange(String min, String max) {
    if (acceptedRatio == null) throw new IllegalStateException("Not a ratio field");
    var low = parseRatio(min);
    var high = parseRatio(max);
    if (low.compareTo(high) > 0) throw new IllegalArgumentException("Minimum exceeds maximum");
    String previous = rangeText();
    ratioMinimum = low;
    ratioMaximum = high;
    updateDescription();
    firePropertyChange("kit.rangeText", previous, rangeText());
    repaint();
  }

  private String acceptedText() {
    return acceptedRatio == null ? Long.toString(accepted) : acceptedRatio;
  }

  public JFormattedTextField input() {
    return input;
  }

  public void setAxis(String axis) {
    var label =
        StudioTheme.fg(new JLabel(axis), "cad-axis-" + axis.toLowerCase(java.util.Locale.ROOT));
    label.setFont(StudioTheme.font("numeric"));
    label.setBorder(
        javax.swing.BorderFactory.createEmptyBorder(
            0, StudioTheme.px("space-6"), 0, StudioTheme.px("space-4")));
    input.putClientProperty("JTextField.leadingComponent", label);
    attachScrubHandle(label, false);
  }

  public long value() {
    return accepted;
  }

  public void onCommit(LongConsumer listener) {
    commit = listener;
  }

  public void onEmpty(Runnable listener) {
    emptyCommit = listener;
  }

  public void onEdit(Runnable listener) {
    changed = listener;
  }

  public void setValue(long value) {
    if (acceptedRatio != null) throw new IllegalStateException("Use setRatio for a ratio field");
    accepted = value;
    unset = false;
    editing = false;
    submittedText = null;
    mixed = false;
    input.putClientProperty("JTextField.placeholderText", null);
    setInputText(Long.toString(value));
    setInvalidMessage(null);
    firePropertyChange("kit.accepted", false, true);
  }

  public void acceptInput() {
    if (input.getText().isEmpty()) setUnset();
    else if (acceptedRatio != null) setRatio(input.getText());
    else setValue(parse(input.getText()));
  }

  public void setRange(long min, long max) {
    setRange(min, max, null);
  }

  /// Binds an explanation to the limits that actually reject an integer. An asynchronous provider
  /// may already be working on a different answer by the time the user submits.
  public void setRange(long min, long max, LongFunction<String> refusal) {
    if (acceptedRatio != null) {
      setRatioRange(min + "/1", max + "/1");
      return;
    }
    if (min > max) throw new IllegalArgumentException("Minimum exceeds maximum");
    String previous = rangeText();
    minimum = min;
    maximum = max;
    rangeRefusal = refusal;
    updateDescription();
    firePropertyChange("kit.rangeText", previous, rangeText());
    repaint();
  }

  public void setRange(Contributions.LevelRange range) {
    setRange(range.lowest(), range.highest());
  }

  public void clearRange() {
    rangeRefusal = null;
    String previous = rangeText();
    minimum = null;
    ratioMinimum = null;
    ratioMaximum = null;
    maximum = null;
    updateDescription();
    firePropertyChange("kit.rangeText", previous, rangeText());
    repaint();
  }

  public String rangeText() {
    if (acceptedRatio != null)
      return ratioMinimum == null ? "" : ratioMinimum + " to " + ratioMaximum;
    return minimum == null ? "" : minimum + " to " + maximum;
  }

  public void setInvalidMessage(String message) {
    String previous = invalid;
    invalid = message;
    if (message != null) submittedText = null;
    input.putClientProperty("JComponent.outline", message == null ? null : "error");
    updateDescription();
    firePropertyChange("kit.invalidMessage", previous, message);
    repaint();
  }

  public String invalidMessage() {
    return invalid;
  }

  public void setDisabledReason(String reason) {
    String previous = input.getToolTipText();
    input.setEnabled(reason == null);
    input.setToolTipText(reason);
    updateDescription();
    firePropertyChange("kit.disabledReason", previous, reason);
  }

  public void setPending(boolean value) {
    boolean previous = pending;
    pending = value;
    if (previous && !value) submittedText = null;
    input.setEditable(!value);
    if (value && isDisplayable()) timer.start();
    else timer.stop();
    updateDescription();
    firePropertyChange("kit.pending", previous, value);
    repaint();
  }

  public boolean isPending() {
    return pending;
  }

  /// Sets the action used when Escape is pressed again during a pending save.
  public void cancelPendingSave(Runnable cancel) {
    cancelPendingSave = cancel;
  }

  /// Carries a pending submission across an Inspector relayout.
  public void copyPendingFrom(NumberField previous) {
    submittedText = previous.submittedText;
    cancelPendingSave = previous.cancelPendingSave;
    setPending(previous.pending);
  }

  public String disabledReason() {
    return input.getToolTipText();
  }

  public void setMixed(boolean value) {
    unset = false;
    mixed = value;
    editing = false;
    submittedText = null;
    input.putClientProperty("JTextField.placeholderText", value ? "Mixed" : null);
    setInputText(value ? "" : acceptedText());
    updateDescription();
  }

  public void setUnset() {
    unset = true;
    mixed = false;
    editing = false;
    submittedText = null;
    input.putClientProperty("JTextField.placeholderText", "Not set");
    setInputText("");
    setInvalidMessage(null);
    firePropertyChange("kit.accepted", false, true);
    updateDescription();
  }

  public void setInherited(boolean inherited) {
    StudioTheme.fg(input, inherited ? "text-secondary" : "text-primary");
  }

  void setSourceDescription(String description) {
    sourceDescription = description;
    updateDescription();
  }

  private void updateDescription() {
    var parts = new java.util.StringJoiner(" ");
    if (!unit.getText().isEmpty()) parts.add("Unit: " + unit.getText() + ".");
    if (!rangeText().isEmpty()) parts.add("Allowed range: " + rangeText() + ".");
    if (sourceDescription != null) parts.add(sourceDescription);
    if (mixed) parts.add("Mixed values.");
    if (unset) parts.add("Not set.");
    if (pending) parts.add("Saving.");
    if (input.getToolTipText() != null) parts.add(input.getToolTipText());
    if (invalid != null) parts.add(invalid);
    input
        .getAccessibleContext()
        .setAccessibleDescription(parts.length() == 0 ? null : parts.toString());
  }

  /// Connects the row label or an axis letter to horizontal scrubbing.
  public void setScrubHandle(JComponent handle) {
    attachScrubHandle(handle, true);
  }

  private void attachScrubHandle(JComponent handle, boolean showIcon) {
    handle.setCursor(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR));
    JLabel label = showIcon && handle instanceof JLabel text ? text : null;
    if (label != null) label.setHorizontalTextPosition(javax.swing.SwingConstants.LEFT);
    var mouse =
        new MouseAdapter() {
          @Override
          public void mouseEntered(MouseEvent e) {
            if (!input.isEnabled() || pending) return;
            hover = true;
            if (label != null) label.setIcon(SCRUB_ICON);
            repaint();
          }

          @Override
          public void mouseExited(MouseEvent e) {
            hover = false;
            if (label != null && !scrubbing) label.setIcon(null);
            repaint();
          }

          @Override
          public void mousePressed(MouseEvent e) {
            if (!input.isEnabled() || pending) return;
            try {
              if (acceptedRatio != null) scrubRatio = parseRatio(input.getText());
              else startValue = parse(input.getText());
            } catch (IllegalArgumentException ex) {
              return;
            }
            startX = e.getXOnScreen();
            scrubbing = true;
            repaint();
          }

          @Override
          public void mouseDragged(MouseEvent e) {
            if (!scrubbing) return;
            long delta = (e.getXOnScreen() - startX) / StudioTheme.px("scrub-step");
            if (acceptedRatio != null) {
              setUserText(steppedRatio(scrubRatio, delta));
              return;
            }
            BigInteger next = BigInteger.valueOf(startValue).add(BigInteger.valueOf(delta));
            if (minimum != null)
              next = next.max(BigInteger.valueOf(minimum)).min(BigInteger.valueOf(maximum));
            next =
                next.max(BigInteger.valueOf(Long.MIN_VALUE))
                    .min(BigInteger.valueOf(Long.MAX_VALUE));
            setUserText(next.toString());
          }

          @Override
          public void mouseReleased(MouseEvent e) {
            if (scrubbing) {
              scrubbing = false;
              if (label != null && !handle.contains(e.getPoint())) label.setIcon(null);
              repaint();
              commit();
            }
          }
        };
    handle.addMouseListener(mouse);
    handle.addMouseMotionListener(mouse);
  }

  private static final javax.swing.Icon SCRUB_ICON =
      new javax.swing.Icon() {
        @Override
        public int getIconWidth() {
          return StudioTheme.px("icon-sm");
        }

        @Override
        public int getIconHeight() {
          return StudioTheme.px("icon-sm");
        }

        @Override
        public void paintIcon(java.awt.Component component, Graphics graphics, int x, int y) {
          var g = (java.awt.Graphics2D) graphics.create();
          try {
            g.setColor(StudioTheme.color("text-muted"));
            g.setStroke(new java.awt.BasicStroke(StudioTheme.px("stroke-hairline")));
            int inset = StudioTheme.px("space-2");
            int left = x + inset;
            int right = x + getIconWidth() - inset;
            int middle = y + getIconHeight() / 2;
            g.drawLine(left, middle, right, middle);
            g.drawLine(left, middle, left + inset, middle - inset);
            g.drawLine(left, middle, left + inset, middle + inset);
            g.drawLine(right, middle, right - inset, middle - inset);
            g.drawLine(right, middle, right - inset, middle + inset);
          } finally {
            g.dispose();
          }
        }
      };

  public void commit() {
    if (pending || !input.isEnabled() || !editing) return;
    String text = input.getText();
    if ((mixed && text.isBlank()) || text.equals(submittedText)) return;
    if (text.isEmpty() && emptyCommit != null) {
      markSubmitted();
      emptyCommit.run();
    } else if (acceptedRatio != null) {
      submitRatio(text);
    } else {
      submitWholeNumber(text);
    }
  }

  private void submitRatio(String text) {
    Ratio next;
    try {
      next = parseRatio(text);
    } catch (IllegalArgumentException e) {
      setInvalidMessage("Enter a number or a fraction with a nonzero denominator.");
      return;
    }
    if (ratioMinimum != null
        && (next.compareTo(ratioMinimum) < 0 || next.compareTo(ratioMaximum) > 0)) {
      setInvalidMessage("Enter a value from " + ratioMinimum + " to " + ratioMaximum + ".");
      return;
    }
    markSubmitted();
    ratioCommit.accept(submittedText.strip());
  }

  private void submitWholeNumber(String text) {
    long next;
    try {
      next = parse(text);
    } catch (IllegalArgumentException e) {
      setInvalidMessage("Enter a whole number.");
      return;
    }
    if (minimum != null && (next < minimum || next > maximum)) {
      var explanation = rangeRefusal == null ? null : rangeRefusal.apply(next);
      setInvalidMessage(
          explanation != null
              ? explanation
              : "Enter a value from " + minimum + " to " + maximum + ".");
      return;
    }
    markSubmitted();
    commit.accept(next);
  }

  private void markSubmitted() {
    setInvalidMessage(null);
    // The owner may synchronously accept, refuse, or start a pending save from its callback.
    submittedText = input.getText();
  }

  public void restore() {
    editing = false;
    String restored =
        pending && submittedText != null ? submittedText : mixed || unset ? "" : acceptedText();
    if (!pending) submittedText = null;
    setInputText(restored);
    setInvalidMessage(null);
    firePropertyChange("kit.restore", false, true);
  }

  private void setInputText(String text) {
    updatingText = true;
    try {
      input.setText(text);
    } finally {
      updatingText = false;
    }
  }

  private void setUserText(String text) {
    if (!input.getText().equals(text)) input.setText(text);
  }

  private void step(long delta) {
    if (!input.isEnabled() || pending) return;
    if (acceptedRatio != null) {
      try {
        setUserText(steppedRatio(parseRatio(input.getText()), delta));
      } catch (IllegalArgumentException ignored) {
        // An incomplete edit remains available for correction.
      }
      return;
    }
    try {
      long value = parse(input.getText());
      BigInteger next = BigInteger.valueOf(value).add(BigInteger.valueOf(delta));
      if (minimum != null)
        next = next.max(BigInteger.valueOf(minimum)).min(BigInteger.valueOf(maximum));
      setUserText(Long.toString(next.longValueExact()));
    } catch (IllegalArgumentException | ArithmeticException ignored) {
      // An incomplete or overflowing edit remains available for correction.
    }
  }

  private record Ratio(BigInteger rise, BigInteger run) implements Comparable<Ratio> {
    @Override
    public int compareTo(Ratio other) {
      return rise.multiply(other.run).compareTo(other.rise.multiply(run));
    }

    java.math.BigDecimal decimal() {
      return new java.math.BigDecimal(rise)
          .divide(new java.math.BigDecimal(run), java.math.MathContext.DECIMAL64);
    }

    @Override
    public String toString() {
      return rise + "/" + run;
    }
  }

  private static Ratio parseRatio(String text) {
    String value = text.strip();
    ExactNumber.parse(value);
    int slash = value.indexOf('/');
    if (slash >= 0)
      return new Ratio(
          new BigInteger(value.substring(0, slash)), new BigInteger(value.substring(slash + 1)));
    int point = value.indexOf('.');
    if (point >= 0) {
      String digits = value.substring(0, point) + value.substring(point + 1);
      return new Ratio(new BigInteger(digits), BigInteger.TEN.pow(value.length() - point - 1));
    }
    return new Ratio(new BigInteger(value), BigInteger.ONE);
  }

  private String steppedRatio(Ratio ratio, long delta) {
    var next = new Ratio(ratio.rise().add(BigInteger.valueOf(delta)), ratio.run());
    if (ratioMinimum != null && next.compareTo(ratioMinimum) < 0) next = ratioMinimum;
    if (ratioMaximum != null && next.compareTo(ratioMaximum) > 0) next = ratioMaximum;
    return next.toString();
  }

  /// Parses a whole-number expression containing additions and subtractions.
  public static long parse(String text) {
    String expression = text.replaceAll("\\s+", "");
    if (!expression.matches("[+-]?\\d+(?:[+-]\\d+)*")) throw new IllegalArgumentException();
    var terms = java.util.regex.Pattern.compile("[+-]?\\d+").matcher(expression);
    BigInteger result = BigInteger.ZERO;
    while (terms.find()) result = result.add(new BigInteger(terms.group()));
    try {
      return result.longValueExact();
    } catch (ArithmeticException e) {
      throw new IllegalArgumentException(e);
    }
  }

  private void bind(String key, String name, Runnable action) {
    input.getInputMap().put(KeyStroke.getKeyStroke(key), name);
    input
        .getActionMap()
        .put(
            name,
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent e) {
                action.run();
              }
            });
  }

  @Override
  public void addNotify() {
    super.addNotify();
    if (pending) timer.start();
  }

  @Override
  public void removeNotify() {
    timer.stop();
    super.removeNotify();
  }

  @Override
  protected void paintChildren(Graphics g) {
    super.paintChildren(g);
    if (pending) {
      int width = getWidth() / 3;
      int travel = Math.max(1, getWidth() - width);
      int x =
          (int)
              ((System.currentTimeMillis() % Tokens.get().millis("motion-loop"))
                  * travel
                  / Tokens.get().millis("motion-loop"));
      g.setColor(StudioTheme.color("accent"));
      g.fillRect(
          x,
          getHeight() - StudioTheme.px("progress-compact-height"),
          width,
          StudioTheme.px("progress-compact-height"));
    } else if ((hover || scrubbing || input.hasFocus())
        && (minimum != null || ratioMinimum != null)
        && !mixed) {
      try {
        double fraction;
        if (acceptedRatio != null) {
          var value = parseRatio(input.getText()).decimal();
          var low = ratioMinimum.decimal();
          var high = ratioMaximum.decimal();
          fraction =
              high.compareTo(low) == 0
                  ? 1
                  : value
                      .subtract(low)
                      .divide(high.subtract(low), java.math.MathContext.DECIMAL64)
                      .doubleValue();
        } else {
          long value = parse(input.getText());
          fraction =
              maximum.equals(minimum)
                  ? 1
                  : BigInteger.valueOf(value).subtract(BigInteger.valueOf(minimum)).doubleValue()
                      / BigInteger.valueOf(maximum)
                          .subtract(BigInteger.valueOf(minimum))
                          .doubleValue();
        }
        g.setColor(StudioTheme.color("accent"));
        g.fillRect(
            0,
            getHeight() - StudioTheme.px("progress-compact-height"),
            (int) (getWidth() * Math.clamp(fraction, 0, 1)),
            StudioTheme.px("progress-compact-height"));
      } catch (IllegalArgumentException ignored) {
      }
    }
  }
}
