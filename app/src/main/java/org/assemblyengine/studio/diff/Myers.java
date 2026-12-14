package org.assemblyengine.studio.diff;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/// Myers' O(ND) difference over two sequences of ids, in linear space.
///
/// Callers give each distinct line or word an id, so equality is an integer compare. The script
/// lists every element of both sequences in order: an element both have, one only `a` has, or one
/// only `b` has. The search splits the problem at the middle of the shortest edit path and recurses
/// on the halves, so memory stays proportional to the input however many lines differ.
final class Myers {
  /// What a script entry says about its elements.
  enum Op {
    EQUAL,
    DELETE,
    INSERT
  }

  /// One entry of the script. An index is -1 on the side the element is absent from.
  ///
  /// @param op what the entry does
  /// @param a the element's index in the first sequence
  /// @param b the element's index in the second sequence
  record Edit(Op op, int a, int b) {}

  private final int[] a;
  private final int[] b;
  private final List<Edit> out = new ArrayList<>();

  private Myers(int[] a, int[] b) {
    this.a = a;
    this.b = b;
  }

  /// The script that turns `a` into `b`.
  static List<Edit> diff(int[] a, int[] b) {
    var myers = new Myers(a, b);
    myers.compare(0, a.length, 0, b.length);
    return myers.out;
  }

  private void compare(int aLow, int aHigh, int bLow, int bHigh) {
    int prefix = 0;
    while (aLow + prefix < aHigh && bLow + prefix < bHigh && a[aLow + prefix] == b[bLow + prefix]) {
      prefix++;
    }
    for (int i = 0; i < prefix; i++) {
      out.add(new Edit(Op.EQUAL, aLow + i, bLow + i));
    }
    aLow += prefix;
    bLow += prefix;

    int suffix = 0;
    while (aHigh - suffix > aLow
        && bHigh - suffix > bLow
        && a[aHigh - 1 - suffix] == b[bHigh - 1 - suffix]) {
      suffix++;
    }
    int aEnd = aHigh - suffix;
    int bEnd = bHigh - suffix;

    if (aLow == aEnd) {
      insert(bLow, bEnd);
    } else if (bLow == bEnd) {
      delete(aLow, aEnd);
    } else {
      var split = middleSnake(aLow, aEnd, bLow, bEnd);
      if (split == null) {
        // Nothing in common, so the whole middle is replaced.
        delete(aLow, aEnd);
        insert(bLow, bEnd);
      } else {
        compare(aLow, split[0], bLow, split[1]);
        compare(split[0], aEnd, split[1], bEnd);
      }
    }

    for (int i = 0; i < suffix; i++) {
      out.add(new Edit(Op.EQUAL, aEnd + i, bEnd + i));
    }
  }

  private void delete(int from, int to) {
    for (int i = from; i < to; i++) {
      out.add(new Edit(Op.DELETE, i, -1));
    }
  }

  private void insert(int from, int to) {
    for (int i = from; i < to; i++) {
      out.add(new Edit(Op.INSERT, -1, i));
    }
  }

  /// Finds a point on a shortest edit path by searching forward from the start and backward from
  /// the end of the ranges until the two searches meet.
  ///
  /// @return the point as absolute indexes into `a` and `b`, or null when the ranges share no
  ///   element
  private int[] middleSnake(int aLow, int aHigh, int bLow, int bHigh) {
    int n = aHigh - aLow;
    int m = bHigh - bLow;
    int maxD = (n + m + 1) / 2;
    int offset = maxD;
    int length = 2 * maxD + 2;
    var forward = new int[length];
    var backward = new int[length];
    Arrays.fill(forward, -1);
    Arrays.fill(backward, -1);
    forward[offset + 1] = 0;
    backward[offset + 1] = 0;
    int delta = n - m;
    // When the lengths differ by an odd number the paths meet during a forward step, otherwise
    // during a backward one.
    boolean front = delta % 2 != 0;
    int forwardStart = 0;
    int forwardEnd = 0;
    int backwardStart = 0;
    int backwardEnd = 0;

    for (int d = 0; d < maxD; d++) {
      for (int k = -d + forwardStart; k <= d - forwardEnd; k += 2) {
        int index = offset + k;
        int x;
        if (k == -d || (k != d && forward[index - 1] < forward[index + 1])) {
          x = forward[index + 1];
        } else {
          x = forward[index - 1] + 1;
        }
        int y = x - k;
        while (x < n && y < m && a[aLow + x] == b[bLow + y]) {
          x++;
          y++;
        }
        forward[index] = x;
        if (x > n) {
          forwardEnd += 2;
        } else if (y > m) {
          forwardStart += 2;
        } else if (front) {
          int other = offset + delta - k;
          if (other >= 0 && other < length && backward[other] != -1) {
            int mirrored = n - backward[other];
            if (x >= mirrored) {
              return new int[] {aLow + x, bLow + y};
            }
          }
        }
      }

      for (int k = -d + backwardStart; k <= d - backwardEnd; k += 2) {
        int index = offset + k;
        int x;
        if (k == -d || (k != d && backward[index - 1] < backward[index + 1])) {
          x = backward[index + 1];
        } else {
          x = backward[index - 1] + 1;
        }
        int y = x - k;
        while (x < n && y < m && a[aHigh - 1 - x] == b[bHigh - 1 - y]) {
          x++;
          y++;
        }
        backward[index] = x;
        if (x > n) {
          backwardEnd += 2;
        } else if (y > m) {
          backwardStart += 2;
        } else if (!front) {
          int other = offset + delta - k;
          if (other >= 0 && other < length && forward[other] != -1) {
            int forwardX = forward[other];
            int forwardY = offset + forwardX - other;
            int mirrored = n - x;
            if (forwardX >= mirrored) {
              return new int[] {aLow + forwardX, bLow + forwardY};
            }
          }
        }
      }
    }
    return null;
  }
}
