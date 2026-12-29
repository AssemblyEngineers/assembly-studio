package org.assemblyengine.studio.ui.kit;

import java.awt.BorderLayout;
import java.awt.Cursor;
import java.awt.Graphics;
import java.awt.Point;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.math.BigInteger;
import java.util.Objects;
import java.util.StringJoiner;
import java.util.function.Consumer;
import java.util.function.Function;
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
import org.assemblyengine.studio.serve.ExactNumber;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Tokens;
import org.assemblyengine.studio.ui.AnchorPlacement;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.StudioPanel;
import org.jspecify.annotations.Nullable;

/// An exact number editor. The owner accepts a submitted value or reports a refusal.
public final class NumberField extends StudioPanel implements Refusable {
  // Its help opens under the field rather than under the pointer, which would put it on the value.
  private final JFormattedTextField input =
      new JFormattedTextField() {
        @Override
        public @Nullable Point getToolTipLocation(MouseEvent event) {
          return AnchorPlacement.tip(this, event);
        }
      };

  /// The client property set on the input while dragging commits it, so the value wasn't typed.
  public static final String SCRUBBED = "kit.scrubbed";

  private final JLabel unit = new JLabel();
  private final Timer timer;
  private LongConsumer commit = value -> {};
  private @Nullable Runnable emptyCommit;
  private long accepted;
  private @Nullable String acceptedRatio;
  private Consumer<String> ratioCommit = value -> {};
  private @Nullable Ratio ratioMinimum;
  private @Nullable Ratio ratioMaximum;
  private @Nullable Ratio scrubRatio;
  private @Nullable WholeRange wholeRange;
  private @Nullable Function<String, @Nullable String> rangeRefusal;
  private boolean mixed;
  private boolean unset;
  private boolean pending;
  private boolean hover;
  private boolean scrubbing;
  private int startX;
  private long startValue;
  private @Nullable Refusal refusal;
  private @Nullable String disabledReason;
  private @Nullable String sourceDescription;
  private String guidance = "";
  private boolean commitOnFocusLost = true;
  private @Nullable String keptDraft;
  private boolean selectOnFocus;
  private boolean updatingText;
  private boolean editing;
  private @Nullable String submittedText;
  private @Nullable Runnable cancelPendingSave;
  private Runnable changed = () -> {};

  private record Refusal(String message, boolean rangeBound) {}

  /// Inclusive bounds used for display, stepping and whole-number commits.
  public record WholeRange(long minimum, long maximum) {
    public WholeRange {
      if (minimum > maximum) throw new IllegalArgumentException("Minimum exceeds maximum");
    }

    private boolean contains(long value) {
      return value >= minimum && value <= maximum;
    }

    private BigInteger clamp(BigInteger value) {
      return value.max(BigInteger.valueOf(minimum)).min(BigInteger.valueOf(maximum));
    }
  }

  public NumberField(String name, long value, @Nullable String suffix) {
    super(new BorderLayout());
    setOpaque(false);
    accepted = value;
    input.setText(Long.toString(value));
    input.setColumns(5);
    AnchorPlacement.tipOn(input, AnchorPlacement.Side.BELOW);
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
    watchHover();
    timer = new Timer(Math.max(1, Tokens.get().millis("motion-loop") / 30), e -> repaint());
    updateDescription();
  }

  private void watchHover() {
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
    if (!input.isEnabled()) return;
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
            // A refusal belongs to an earlier draft, so typing the accepted value again has to be
            // submitted too. Nothing else would take the message away.
            boolean unsettled = invalidMessage() != null || !input.getText().equals(acceptedText());
            boolean kept = input.getText().equals(keptDraft);
            if (!e.isTemporary() && commitOnFocusLost && !pending && unsettled && !kept) commit();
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

  public void setDraftInvalidMessage(@Nullable String message) {
    setInvalidMessage(message);
  }

  public void setDraftValue(long value) {
    setValue(value);
  }

  /// A rise/run editor. Arrow and scrub steps adjust the rise by one while preserving the run.
  public static NumberField ratio(String name, String value, @Nullable String unit) {
    String suffix = "blocks per block".equals(unit) ? "rise/run" : unit;
    var field = new NumberField(name, 0, suffix);
    field.setRatio(value);
    return field;
  }

  public void onRatioCommit(Consumer<String> listener) {
    ratioCommit = listener;
  }

  public @Nullable String ratioValue() {
    return acceptedRatio;
  }

  public void setRatio(String value) {
    parseRatio(value);
    String previousRange = wholeRange() == null ? null : rangeText();
    acceptedRatio = value.strip();
    unset = false;
    editing = false;
    submittedText = null;
    mixed = false;
    input.putClientProperty("JTextField.placeholderText", null);
    setInputText(acceptedRatio);
    setInvalidMessage(null);
    if (previousRange != null) rangeChanged(previousRange);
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
    rangeChanged(previous);
  }

  private String acceptedText() {
    return acceptedRatio == null ? Long.toString(accepted) : acceptedRatio;
  }

  /// The document spelling restored when the control has no draft, including inherited values.
  public String acceptedDisplayText() {
    return mixed || unset ? "" : acceptedText();
  }

  public JFormattedTextField input() {
    return input;
  }

  /// Changes the unit shown after the value, such as "block" for one and "blocks" for more. A field
  /// built without a unit has no place for one, so it keeps none.
  public void setUnit(String suffix) {
    if (unit.getText().isEmpty() || suffix == null || suffix.isEmpty()) return;
    unit.setText(suffix);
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
  public void setRange(long min, long max, @Nullable LongFunction<String> refusal) {
    if (acceptedRatio != null) {
      setRatioRange(min + "/1", max + "/1");
      return;
    }
    var range = new WholeRange(min, max);
    setRangeValidation(
        range,
        refusal == null
            ? null
            : text -> {
              long value;
              try {
                value = parse(text);
              } catch (IllegalArgumentException incomplete) {
                return null;
              }
              return range.contains(value) ? null : refusal.apply(value);
            });
  }

  public void clearRange() {
    String previous = rangeText();
    rangeRefusal = null;
    wholeRange = null;
    ratioMinimum = null;
    ratioMaximum = null;
    rangeChanged(previous);
  }

  /// Installs the display bounds and draft validation together. The callback receives the exact
  /// draft text and returns null for incomplete or allowed input. Ratio bounds are set separately.
  /// Owners still check any conditions beyond these bounds when they receive a commit.
  public void setRangeValidation(
      @Nullable WholeRange range, @Nullable Function<String, @Nullable String> refusal) {
    if (acceptedRatio != null && range != null)
      throw new IllegalArgumentException("Use setRatioRange for a ratio field");
    String previous = rangeText();
    wholeRange = range;
    rangeRefusal = refusal;
    rangeChanged(previous);
  }

  private void rangeChanged(String previousRange) {
    if (!previousRange.equals(rangeText())) updateTooltip();
    String previousInvalid = invalidMessage();
    // Only range refusals depend on the published bounds. Parse and save errors belong to the
    // draft or submission that produced them.
    if (refusal != null && refusal.rangeBound()) refusal = rangeFailure(draftRangeRefusal());
    if (Objects.equals(previousInvalid, invalidMessage())) {
      updateDescription();
      repaint();
    } else {
      publishValidation(previousInvalid);
    }
    firePropertyChange("kit.rangeText", previousRange, rangeText());
  }

  private @Nullable String draftRangeRefusal() {
    String text = input.getText();
    String bounds;
    try {
      bounds =
          acceptedRatio == null
              ? wholeNumberRangeRefusal(parse(text), text)
              : ratioRangeRefusal(parseRatio(text));
    } catch (IllegalArgumentException incomplete) {
      return null;
    }
    return bounds != null || rangeRefusal == null ? bounds : rangeRefusal.apply(text);
  }

  /// Replaces the previous edit's error with feedback for the draft that is now being typed.
  public void validateDraft() {
    refuseRange(rangeRefusal == null ? null : rangeRefusal.apply(input.getText()));
  }

  public String rangeText() {
    if (acceptedRatio != null)
      return ratioMinimum == null ? "" : ratioMinimum + " to " + ratioMaximum;
    return wholeRange == null ? "" : wholeRange.minimum() + " to " + wholeRange.maximum();
  }

  @Nullable WholeRange wholeRange() {
    return acceptedRatio == null ? wholeRange : null;
  }

  public void setInvalidMessage(@Nullable String message) {
    setRefusal(message == null ? null : new Refusal(message, false));
  }

  /// Records a range refusal, which can change during a refresh.
  public void refuseRange(@Nullable String message) {
    setRefusal(rangeFailure(message));
  }

  private static @Nullable Refusal rangeFailure(@Nullable String message) {
    return message == null ? null : new Refusal(message, true);
  }

  private void setRefusal(@Nullable Refusal next) {
    String previous = invalidMessage();
    refusal = next;
    if (next != null) submittedText = null;
    publishValidation(previous);
  }

  private void publishValidation(@Nullable String previous) {
    String message = invalidMessage();
    input.putClientProperty("JComponent.outline", message == null ? null : "error");
    updateDescription();
    firePropertyChange("kit.invalidMessage", previous, message);
    repaint();
  }

  @Override
  public @Nullable String invalidMessage() {
    return refusal == null ? null : refusal.message();
  }

  public void setDisabledReason(@Nullable String reason) {
    String previous = disabledReason;
    if (reason != null) cancelScrub();
    input.setEnabled(reason == null);
    disabledReason = reason;
    updateTooltip();
    updateDescription();
    firePropertyChange("kit.disabledReason", previous, reason);
  }

  public void setPending(boolean value) {
    boolean previous = pending;
    pending = value;
    if (value) cancelScrub();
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

  /// Keeps the present draft, whose save was refused, from being saved by losing focus.
  public void holdDraft() {
    keptDraft = input.getText();
  }

  /// Allows a later commit of the same draft when the owner declines to start a save.
  public void submissionDeclined() {
    if (!pending) submittedText = null;
  }

  /// Sets the action used when Escape is pressed again during a pending save.
  public void cancelPendingSave(@Nullable Runnable cancel) {
    cancelPendingSave = cancel;
  }

  /// Carries a pending submission across an Inspector relayout.
  public void copyPendingFrom(NumberField previous) {
    submittedText = previous.submittedText;
    cancelPendingSave = previous.cancelPendingSave;
    setPending(previous.pending);
  }

  public @Nullable String disabledReason() {
    return disabledReason;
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

  /// Keeps declaration help alongside the range and edit state, which can change while focused.
  public void setGuidance(String text) {
    guidance = text;
    updateTooltip();
    updateDescription();
  }

  private @Nullable String rangeDescription() {
    String range = rangeText();
    return range.isEmpty() ? null : "Allowed range: " + range + ".";
  }

  private void updateTooltip() {
    String range = rangeDescription();
    if (range == null && guidance.isEmpty()) {
      input.setToolTipText(disabledReason);
      return;
    }
    var parts = new StringJoiner(" ");
    if (disabledReason != null) parts.add(disabledReason);
    if (!guidance.isEmpty()) parts.add(guidance);
    if (range != null) parts.add(range);
    input.setToolTipText(tooltipText(parts.toString()));
  }

  private String tooltipText(String text) {
    var metrics = input.getFontMetrics(StudioTheme.font("ui-body"));
    int width = StudioTheme.px("dialog-width-compact");
    return metrics.stringWidth(text) <= width
        ? Html.literal(text)
        : "<html>" + PopupText.wrap(text, metrics, width) + "</html>";
  }

  private void updateDescription() {
    var parts = new StringJoiner(" ");
    if (!guidance.isEmpty()) parts.add(guidance);
    if (!unit.getText().isEmpty()) parts.add("Unit: " + unit.getText() + ".");
    String range = rangeDescription();
    if (range != null) parts.add(range);
    if (sourceDescription != null) parts.add(sourceDescription);
    if (mixed) parts.add("Mixed values.");
    if (unset) parts.add("Not set.");
    if (pending) parts.add("Saving.");
    if (disabledReason != null) parts.add(disabledReason);
    if (invalidMessage() != null) parts.add(invalidMessage());
    input
        .getAccessibleContext()
        .setAccessibleDescription(parts.length() == 0 ? null : parts.toString());
  }

  /// Connects the row label or an axis letter to horizontal scrubbing.
  public void setScrubHandle(JComponent handle) {
    attachScrubHandle(handle, true);
  }

  private void cancelScrub() {
    // Reject the release of a drag that was interrupted, leaving its text available to submit.
    if (!scrubbing) return;
    scrubbing = false;
    repaint();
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
              // A scrub of a ratio starts only once mousePressed has read its value.
              setUserText(steppedRatio(Objects.requireNonNull(scrubRatio), delta));
              return;
            }
            BigInteger next = BigInteger.valueOf(startValue).add(BigInteger.valueOf(delta));
            if (wholeRange != null) next = wholeRange.clamp(next);
            next =
                next.max(BigInteger.valueOf(Long.MIN_VALUE))
                    .min(BigInteger.valueOf(Long.MAX_VALUE));
            setUserText(next.toString());
          }

          @Override
          public void mouseReleased(MouseEvent e) {
            if (label != null && !handle.contains(e.getPoint())) label.setIcon(null);
            if (scrubbing) {
              scrubbing = false;
              repaint();
              input.putClientProperty(SCRUBBED, Boolean.TRUE);
              try {
                commit();
              } finally {
                input.putClientProperty(SCRUBBED, null);
              }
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
    String refusal = ratioRangeRefusal(next);
    if (refusal != null) {
      refuseRange(refusal);
      return;
    }
    markSubmitted();
    // markSubmitted records the text.
    ratioCommit.accept(Objects.requireNonNull(submittedText).strip());
  }

  private @Nullable String ratioRangeRefusal(Ratio value) {
    return ratioMinimum != null
            && ratioMaximum != null
            && (value.compareTo(ratioMinimum) < 0 || value.compareTo(ratioMaximum) > 0)
        ? "Enter a value from " + rangeText() + "."
        : null;
  }

  private void submitWholeNumber(String text) {
    long next;
    try {
      next = parse(text);
    } catch (IllegalArgumentException e) {
      setInvalidMessage("Enter a whole number.");
      return;
    }
    String refusal = wholeNumberRangeRefusal(next, text);
    if (refusal != null) {
      refuseRange(refusal);
      return;
    }
    markSubmitted();
    commit.accept(next);
  }

  private @Nullable String wholeNumberRangeRefusal(long value, String text) {
    if (wholeRange == null || wholeRange.contains(value)) return null;
    String explanation = rangeRefusal == null ? null : rangeRefusal.apply(text);
    return explanation != null ? explanation : "Enter a value from " + rangeText() + ".";
  }

  private void markSubmitted() {
    setInvalidMessage(null);
    // The owner may synchronously accept, refuse, or start a pending save from its callback.
    submittedText = input.getText();
  }

  public void restore() {
    editing = false;
    String restored = pending && submittedText != null ? submittedText : acceptedDisplayText();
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
      if (wholeRange != null) next = wholeRange.clamp(next);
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
        && (wholeRange != null || ratioMinimum != null)
        && !mixed) {
      try {
        double fraction;
        if (acceptedRatio != null) {
          var value = parseRatio(input.getText()).decimal();
          // Only the ratio bounds can have let a ratio field this far: it has no whole range.
          var low = Objects.requireNonNull(ratioMinimum).decimal();
          var high = Objects.requireNonNull(ratioMaximum).decimal();
          fraction =
              high.compareTo(low) == 0
                  ? 1
                  : value
                      .subtract(low)
                      .divide(high.subtract(low), java.math.MathContext.DECIMAL64)
                      .doubleValue();
        } else {
          long value = parse(input.getText());
          // And only a ratio field has ratio bounds, so this one was let in by its whole range.
          var whole = Objects.requireNonNull(wholeRange);
          fraction =
              whole.maximum() == whole.minimum()
                  ? 1
                  : BigInteger.valueOf(value)
                          .subtract(BigInteger.valueOf(whole.minimum()))
                          .doubleValue()
                      / BigInteger.valueOf(whole.maximum())
                          .subtract(BigInteger.valueOf(whole.minimum()))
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
