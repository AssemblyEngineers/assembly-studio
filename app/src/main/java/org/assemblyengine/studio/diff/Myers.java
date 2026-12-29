package org.assemblyengine.studio.diff;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;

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
      var split = new MiddleSearch(aLow, aEnd, bLow, bEnd).split();
      if (split == null) {
        // Nothing in common, so the whole middle is replaced.
        delete(aLow, aEnd);
        insert(bLow, bEnd);
      } else {
        compare(aLow, split.a(), bLow, split.b());
        compare(split.a(), aEnd, split.b(), bEnd);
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

  private record Point(int a, int b) {}

  private final class MiddleSearch {
    private final int aLow;
    private final int bLow;
    private final int n;
    private final int m;
    private final int maxD;
    private final int delta;
    private final Frontier forward;
    private final Frontier backward;

    MiddleSearch(int aLow, int aHigh, int bLow, int bHigh) {
      this.aLow = aLow;
      this.bLow = bLow;
      n = aHigh - aLow;
      m = bHigh - bLow;
      maxD = (n + m + 1) / 2;
      delta = n - m;
      forward = new Frontier(aLow, bLow, 1);
      backward = new Frontier(aHigh - 1, bHigh - 1, -1);
    }

    /// An absolute point on a shortest edit path, or null when the ranges share no element.
    @Nullable Point split() {
      // An odd difference in lengths meets on the forward step, with one extra edit in front.
      boolean odd = delta % 2 != 0;
      for (int d = 0; d < maxD; d++) {
        var meeting = forward.advance(d, backward, odd);
        if (meeting != null) return meeting;
        meeting = backward.advance(d, forward, !odd);
        if (meeting != null) return meeting;
      }
      return null;
    }

    /// Each diagonal stores its farthest `a` distance measured from this frontier's origin. On
    /// diagonal `k`, the companion `b` distance is `x - k` in either direction.
    private final class Frontier {
      private final int aOrigin;
      private final int bOrigin;
      private final int step;
      private final int[] furthest = new int[2 * maxD + 2];
      private int startTrim;
      private int endTrim;

      Frontier(int aOrigin, int bOrigin, int step) {
        this.aOrigin = aOrigin;
        this.bOrigin = bOrigin;
        this.step = step;
        Arrays.fill(furthest, -1);
        furthest[maxD + 1] = 0;
      }

      @Nullable Point advance(int d, Frontier opposite, boolean checkOverlap) {
        for (int k = -d + startTrim; k <= d - endTrim; k += 2) {
          int index = maxD + k;
          int x = afterEdit(d, k, index);
          x = followMatches(x, x - k);
          furthest[index] = x;
          // Once a path exhausts either range, farther diagonals on that side cannot meet.
          if (x > n) endTrim += 2;
          else if (x - k > m) startTrim += 2;
          else if (checkOverlap) {
            var meeting = overlap(k, x, opposite);
            if (meeting != null) return meeting;
          }
        }
        return null;
      }

      private int afterEdit(int d, int k, int index) {
        // On an interior tie, advance on `a` to keep the choice of shortest scripts stable.
        if (k == -d || (k != d && furthest[index - 1] < furthest[index + 1]))
          return furthest[index + 1];
        return furthest[index - 1] + 1;
      }

      private int followMatches(int x, int y) {
        while (x < n && y < m && a[aOrigin + step * x] == b[bOrigin + step * y]) {
          x++;
          y++;
        }
        return x;
      }

      private @Nullable Point overlap(int k, int x, Frontier opposite) {
        int otherK = delta - k;
        int otherIndex = maxD + otherK;
        if (otherIndex < 0 || otherIndex >= opposite.furthest.length) return null;
        int otherX = opposite.furthest[otherIndex];
        if (otherX == -1 || x < n - otherX) return null;
        // Take the forward endpoint in both searches to retain the same edit ordering.
        int forwardX = step > 0 ? x : otherX;
        int forwardK = step > 0 ? k : otherK;
        return new Point(aLow + forwardX, bLow + (forwardX - forwardK));
      }
    }
  }
}
