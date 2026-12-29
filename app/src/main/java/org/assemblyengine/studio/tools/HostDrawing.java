package org.assemblyengine.studio.tools;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.studio.serve.Point;
import org.jspecify.annotations.Nullable;

/// Where a drawing the host writes stands, from its first point to the offer left once it is saved.
/// The host prints it, so it holds no worker id, and a restart leaves it where it is.
sealed interface HostDrawing {
  String KEPT = "The engine connection changed. Your drawing is kept.";

  String SAVE_UNCONFIRMED =
      "The engine connection changed while saving. Wait for the result, or cancel to stop"
          + " waiting.";

  /// The person is placing points for `draft`.
  ///
  /// @param heightOf the box whose height alone is changing, or null when the whole shape is drawn
  /// @param returnTo the offer a cancelled height change goes back to, or null when it started from
  ///   somewhere else
  record Open(
      ToolSession.HostDraft draft, @Nullable List<Point> heightOf, @Nullable HeightOffer returnTo)
      implements HostDrawing {
    public Open {
      heightOf = heightOf == null ? null : List.copyOf(heightOf);
    }

    static Open of(ToolSession.HostDraft draft) {
      return new Open(draft, null, null);
    }

    boolean heightOnly() {
      return heightOf != null;
    }

    /// Whether finishing with `points` would leave a height change where it started, so nothing
    /// needs to be written.
    boolean unchanged(List<Point> points) {
      return heightOnly() && points.equals(heightOf);
    }
  }

  /// The drawing was handed to its print while the connection had lifetime `connection`. Only the
  /// host can report whether it was saved.
  record Saving(Open drawing, long connection) implements HostDrawing {
    /// Whether the save outlived the connection it began on. Its print may never answer, so the
    /// person can stop waiting for it.
    boolean orphanedBy(long lifetime) {
      return connection != lifetime;
    }
  }

  /// A redrawn box was saved at `footprint`, and its height can still change.
  record HeightOffer(ToolSession.HostDraft draft, List<Point> footprint) implements HostDrawing {
    public HeightOffer {
      footprint = List.copyOf(footprint);
    }

    /// The drawing that changes only the height of the saved box, finished with the same label.
    ToolSession.HostDraft changeHeightDraft() {
      // An offer is made only for a draft that can print a height.
      var print = Objects.requireNonNull(draft.heightPrint());
      return new ToolSession.HostDraft(
          "Change height (" + draft.finishLabel().replaceFirst("^Update ", "") + ")",
          "",
          false,
          draft.placement(),
          List.of(),
          (points, done) -> print.print(footprint, points, done),
          null,
          draft.finishLabel());
    }

    /// The saved box's bottom and top, as the offer shows them.
    String facts() {
      return "Box bottom Y " + footprint.getFirst().y() + " · Box top Y " + footprint.getLast().y();
    }
  }

  /// The drawing being placed or saved, or null once only an offer is left.
  default @Nullable Open open() {
    return switch (this) {
      case Open open -> open;
      case Saving saving -> saving.drawing();
      case HeightOffer offer -> null;
    };
  }

  /// What a connection change says about this drawing, or null when it was saved already and only
  /// its height offer is left, so nothing changed.
  default @Nullable String keptNotice() {
    return switch (this) {
      case Open open -> KEPT;
      case Saving saving -> SAVE_UNCONFIRMED;
      case HeightOffer offer -> null;
    };
  }
}
