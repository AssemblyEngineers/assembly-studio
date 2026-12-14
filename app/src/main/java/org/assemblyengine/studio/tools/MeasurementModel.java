package org.assemblyengine.studio.tools;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ToolClient;

/// One value drives both the cursor measurement and the drawing prompt field.
public final class MeasurementModel {
  public enum Dimension {
    NONE,
    WIDTH,
    LENGTH,
    HEIGHT,
    LEVEL
  }

  public record State(
      boolean visible,
      Dimension dimension,
      String label,
      long value,
      String typedText,
      String error) {
    public String displayValue() {
      return typedText == null ? Long.toString(value) : typedText;
    }

    public boolean typing() {
      return typedText != null;
    }
  }

  private final ToolSession session;
  private final Runnable changed;
  private State state = new State(false, Dimension.NONE, "", 0, null, null);
  private ToolSession.HostDraft draft;
  private ToolClient.ToolInfo tool;
  private Point pointer;
  private Point first;
  private int step;
  private long width = 1;
  private long length = 1;
  private String typedText;
  private String error;
  private boolean active;

  public MeasurementModel(ToolSession session, Runnable changed) {
    this.session = Objects.requireNonNull(session);
    this.changed = Objects.requireNonNull(changed);
  }

  public State state() {
    return state;
  }

  public boolean active() {
    return active;
  }

  public void refresh(Point cursor) {
    pointer = cursor;
    var placement = session.placement();
    if (!(placement instanceof ToolClient.Box)) {
      reset();
      return;
    }
    var points = session.drawing();
    if (!active
        || tool != session.tool()
        || draft != session.hostDraft()
        || (points.isEmpty() && first != null)) {
      begin();
    }
    refreshDrawing(points);
    if (step == 3) validateTypedText();
    publish();
  }

  private void refreshDrawing(List<Point> points) {
    if (points.isEmpty()) {
      first = null;
      step = 0;
      typedText = null;
      error = null;
      return;
    }
    first = points.getFirst();
    if (step == 0) step = 1;
    switch (step) {
      case 1 -> {
        if (points.size() == 1 && pointer != null && typedText == null)
          width = blocks(first.x(), pointer.x());
      }
      case 2 -> refreshLength(points);
      case 3 -> {
        if (points.size() > 1) readPlacedFootprint(points.getLast());
      }
      default -> {}
    }
  }

  private void refreshLength(List<Point> points) {
    if (pointer == null || typedText != null) return;
    length = blocks(first.z(), pointer.z());
    error = session.boxDimensionsError(width, length);
    // Only a complete footprint can follow the cursor in the draft during length entry.
    if (error == null && points.size() == 2) session.setBoxDimensions(width, length);
  }

  private void readPlacedFootprint(Point last) {
    width = blocks(first.x(), last.x());
    length = blocks(first.z(), last.z());
  }

  public void typedText(String text) {
    if (!state.visible()) return;
    typedText = text;
    error = null;
    validateTypedText();
    publish();
  }

  public boolean type(char character) {
    if (!state.visible() || !Character.isDigit(character) && character != '-') return false;
    if (character == '-' && typedText != null && !typedText.isEmpty()) return true;
    typedText = (typedText == null ? "" : typedText) + character;
    error = null;
    validateTypedText();
    publish();
    return true;
  }

  private void validateTypedText() {
    if (typedText == null || typedText.isEmpty() || step != 3) return;
    long value;
    try {
      value = parse(typedText);
    } catch (IllegalArgumentException incomplete) {
      return;
    }
    if (dimension() == Dimension.LEVEL) {
      error = session.typedHeightError(value);
      return;
    }
    if (value < 1) {
      error = "Height must be a positive whole number.";
      return;
    }
    long top;
    try {
      top = Math.addExact(Math.min(first.y(), session.drawing().getLast().y()), value - 1);
    } catch (ArithmeticException overflow) {
      error = "Height must be a positive whole number.";
      return;
    }
    error = session.typedHeightError(top);
  }

  public boolean backspace() {
    if (!state.visible()) return false;
    if (typedText != null && !typedText.isEmpty()) {
      typedText = typedText.substring(0, typedText.length() - 1);
      if (typedText.isEmpty()) typedText = null;
      error = null;
      validateTypedText();
      publish();
    } else {
      back();
    }
    return true;
  }

  public boolean escape() {
    if (!state.visible()) return false;
    if (typedText != null) {
      typedText = null;
      error = null;
      publish();
      return true;
    }
    return false;
  }

  public boolean back() {
    if (!active || step == 0) return false;
    typedText = null;
    error = null;
    if (step > 1) {
      step--;
      refresh(pointer);
    } else {
      step = 0;
      session.removeCell();
      refresh(pointer);
    }
    return true;
  }

  public boolean accept() {
    if (!active) return false;
    if (step == 0) {
      if (pointer != null) session.addCell(pointer);
      refresh(pointer);
      return true;
    }
    if (!state.visible()) return false;
    if (step == 1 || step == 2) return acceptSize();
    if (step == 3) return acceptFinal();
    return false;
  }

  public void pointerPlaced() {
    if (!state.visible() || step < 1) return;
    var points = session.drawing();
    if (points.size() > 1) {
      first = points.getFirst();
      readPlacedFootprint(points.getLast());
      step = 3;
      typedText = null;
      error = null;
      publish();
    }
  }

  public boolean adjust(int dx, int dy) {
    if (!state.visible()) return false;
    error = null;
    if (step == 1) {
      width = Math.max(1, plus(width, dx));
      typedText = Long.toString(width);
      error = session.boxDimensionsError(width, currentLength());
    } else if (step == 2) {
      length = Math.max(1, plus(length, dy));
      typedText = Long.toString(length);
      error = session.boxDimensionsError(width, length);
    } else if (dimension() == Dimension.LEVEL) {
      long next = plus(currentLevel(), -dy);
      typedText = Long.toString(next);
      error = session.typedHeightError(next);
    } else {
      long next = Math.max(1, plus(currentHeight(), -dy));
      typedText = Long.toString(next);
      long top;
      try {
        top = Math.addExact(Math.min(first.y(), session.drawing().getLast().y()), next - 1);
      } catch (ArithmeticException overflow) {
        error = "Height is outside the coordinate range.";
        publish();
        return true;
      }
      error = session.typedHeightError(top);
    }
    publish();
    return true;
  }

  private boolean acceptSize() {
    long value;
    try {
      value = typedText == null ? state.value() : parse(typedText);
    } catch (IllegalArgumentException invalid) {
      error = "Type a whole number.";
      publish();
      return true;
    }
    long nextWidth = step == 1 ? value : width;
    long nextLength = step == 2 ? value : currentLength();
    error = session.boxDimensionsError(nextWidth, nextLength);
    if (error != null) {
      publish();
      return true;
    }
    width = nextWidth;
    length = nextLength;
    typedText = null;
    step++;
    error = null;
    if (!session.setBoxDimensions(width, length)) {
      step--;
      error = session.drawingError();
    }
    refresh(pointer);
    return true;
  }

  private boolean acceptFinal() {
    long value;
    try {
      value = typedText == null ? state.value() : parse(typedText);
    } catch (IllegalArgumentException invalid) {
      error = "Type a whole number.";
      publish();
      return true;
    }
    if (dimension() == Dimension.LEVEL) {
      error = session.typedHeightError(value);
      if (error != null) {
        publish();
        return true;
      }
      typedText = null;
      session.addCell(new Point(first.x(), value, first.z()));
      error = session.drawingError();
      if (error != null) {
        typedText = Long.toString(value);
        publish();
        return true;
      }
    } else {
      long base = Math.min(first.y(), session.drawing().getLast().y());
      long top;
      try {
        if (value < 1) throw new ArithmeticException();
        top = Math.addExact(base, value - 1);
      } catch (ArithmeticException invalid) {
        error = "Height must be a positive whole number.";
        publish();
        return true;
      }
      error = session.typedHeightError(top);
      if (error != null) {
        publish();
        return true;
      }
      typedText = null;
      session.setHeight(top, true);
      error = session.drawingError();
      if (error != null) {
        typedText = Long.toString(value);
        publish();
        return true;
      }
    }
    error = null;
    session.commit();
    publish();
    return true;
  }

  private void begin() {
    active = true;
    tool = session.tool();
    draft = session.hostDraft();
    var points = session.drawing();
    first = points.isEmpty() ? null : points.getFirst();
    step = points.isEmpty() ? 0 : points.size() > 1 ? 3 : 1;
    width = length = 1;
    if (step == 3) readPlacedFootprint(points.getLast());
    typedText = null;
    error = null;
  }

  private void reset() {
    active = false;
    tool = null;
    draft = null;
    first = null;
    step = 0;
    width = 1;
    length = 1;
    typedText = null;
    error = null;
    pointer = null;
    publish();
  }

  private Dimension dimension() {
    if (step == 1) return Dimension.WIDTH;
    if (step == 2) return Dimension.LENGTH;
    if (step == 3)
      return session.footprintLevelStep()
              || session.hostDraft() != null && session.hostDraft().pickLevel()
          ? Dimension.LEVEL
          : Dimension.HEIGHT;
    return Dimension.NONE;
  }

  private long currentLength() {
    if (pointer != null && first != null) return blocks(first.z(), pointer.z());
    return Math.max(1, length);
  }

  private long currentHeight() {
    if (session.drawing().size() < 2) return 1;
    return blocks(session.drawing().getFirst().y(), session.drawing().getLast().y());
  }

  private long currentLevel() {
    try {
      return Long.parseLong(session.footprintLevelText());
    } catch (RuntimeException missing) {
      return pointer == null ? 0 : pointer.y();
    }
  }

  private void publish() {
    Dimension dimension = dimension();
    long value =
        switch (dimension) {
          case WIDTH -> Math.max(1, width);
          case LENGTH -> currentLength();
          case HEIGHT -> currentHeight();
          case LEVEL -> currentLevel();
          case NONE -> 0;
        };
    String label =
        switch (dimension) {
          case WIDTH -> "Width";
          case LENGTH -> "Length";
          case HEIGHT -> "Height";
          case LEVEL -> "Level";
          case NONE -> "";
        };
    var next = new State(dimension != Dimension.NONE, dimension, label, value, typedText, error);
    if (next.equals(state)) return;
    state = next;
    changed.run();
  }

  private static long blocks(long from, long to) {
    long difference;
    try {
      difference = Math.subtractExact(to, from);
    } catch (ArithmeticException overflow) {
      return Long.MAX_VALUE;
    }
    if (difference == Long.MIN_VALUE) return Long.MAX_VALUE;
    try {
      return Math.max(1, Math.addExact(Math.abs(difference), 1));
    } catch (ArithmeticException overflow) {
      return Long.MAX_VALUE;
    }
  }

  private static long plus(long value, int delta) {
    try {
      return Math.addExact(value, delta);
    } catch (ArithmeticException overflow) {
      return delta < 0 ? Long.MIN_VALUE : Long.MAX_VALUE;
    }
  }

  private static long parse(String text) {
    return org.assemblyengine.studio.ui.kit.NumberField.parse(text);
  }
}
