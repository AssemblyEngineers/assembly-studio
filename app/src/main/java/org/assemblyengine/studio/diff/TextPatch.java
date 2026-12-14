package org.assemblyengine.studio.diff;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/// Text changes in UTF-16 offsets, without normalizing line endings or splitting words/numbers.
public final class TextPatch {
  private static final Pattern LINE = Pattern.compile("[^\\n]*\\n|[^\\n]+$");
  private static final Pattern TOKEN =
      Pattern.compile("\\r\\n|[\\p{L}\\p{M}\\p{N}_]+|[^\\r\\n\\S]+|.", Pattern.DOTALL);
  private static final Comparator<Change> ORDER =
      Comparator.comparingInt(Change::start).thenComparingInt(Change::end);

  public record Change(int start, int end, String text) {
    int delta() {
      return text.length() - (end - start);
    }

    Change shifted(int offset) {
      return offset == 0 ? this : new Change(start + offset, end + offset, text);
    }
  }

  private TextPatch() {}

  public static List<Change> between(String before, String after) {
    if (before.equals(after)) return List.of();
    var changes = new ArrayList<Change>();
    // Align the unchanged lines before refining the changed regions. A workspace print may
    // replace the whole file even when it changed only one coordinate.
    compare(
        LINE,
        before,
        after,
        (start, end, newStart, newEnd) -> {
          if (start == end || newStart == newEnd) {
            changes.add(new Change(start, end, after.substring(newStart, newEnd)));
          } else {
            compare(
                TOKEN,
                before.substring(start, end),
                after.substring(newStart, newEnd),
                (a, b, c, d) ->
                    changes.add(
                        new Change(
                            start + a, start + b, after.substring(newStart + c, newStart + d))));
          }
        });
    return changes;
  }

  /// Translates the change from base to target onto current text. No patch is returned if current
  /// text has an overlapping change, including competing insertions at the same offset.
  public static Optional<List<Change>> rebase(String base, String target, String current) {
    var patch = between(base, target);
    if (current.equals(base)) return Optional.of(patch);
    var intervening = between(base, current);
    var rebased = new ArrayList<Change>(patch.size());
    int index = 0, shift = 0;
    for (var change : patch) {
      while (index < intervening.size()) {
        var later = intervening.get(index);
        if (overlaps(change, later)) return Optional.empty();
        if (ORDER.compare(later, change) >= 0) break;
        shift += later.delta();
        index++;
      }
      rebased.add(change.shifted(shift));
    }
    return Optional.of(rebased);
  }

  private static boolean overlaps(Change a, Change b) {
    if (a.start() == a.end() && b.start() == b.end()) return a.start() == b.start();
    return a.start() < b.end() && b.start() < a.end();
  }

  public static String apply(String text, List<Change> patch) {
    if (patch.isEmpty()) return text;
    var changed = new StringBuilder(text.length());
    int start = 0;
    for (var change : patch) {
      changed.append(text, start, change.start()).append(change.text());
      start = change.end();
    }
    return changed.append(text, start, text.length()).toString();
  }

  private record Tokens(int[] ids, int[] offsets) {}

  private static Tokens tokens(Pattern pattern, String text, HashMap<String, Integer> names) {
    var matcher = pattern.matcher(text);
    int count = 0;
    while (matcher.find()) count++;
    var ids = new int[count];
    var offsets = new int[count + 1];
    matcher.reset();
    for (int i = 0; matcher.find(); i++) {
      ids[i] = names.computeIfAbsent(matcher.group(), ignored -> names.size());
      offsets[i] = matcher.start();
    }
    offsets[count] = text.length();
    return new Tokens(ids, offsets);
  }

  @FunctionalInterface
  private interface Differences {
    void accept(int start, int end, int newStart, int newEnd);
  }

  private static void compare(Pattern pattern, String before, String after, Differences changes) {
    var names = new HashMap<String, Integer>();
    var old = tokens(pattern, before, names);
    var next = tokens(pattern, after, names);
    int a = 0, b = 0, start = 0, newStart = 0;
    for (var operation : Myers.diff(old.ids(), next.ids())) {
      switch (operation.op()) {
        case DELETE -> a++;
        case INSERT -> b++;
        case EQUAL -> {
          if (start != a || newStart != b)
            changes.accept(
                old.offsets()[start],
                old.offsets()[a],
                next.offsets()[newStart],
                next.offsets()[b]);
          start = ++a;
          newStart = ++b;
        }
      }
    }
    if (start != a || newStart != b)
      changes.accept(
          old.offsets()[start], old.offsets()[a], next.offsets()[newStart], next.offsets()[b]);
  }
}
