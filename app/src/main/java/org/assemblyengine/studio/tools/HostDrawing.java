package org.assemblyengine.studio.tools;

import java.util.List;
import org.assemblyengine.studio.serve.Point;

/// Where a drawing the host writes stands, from its first point to the offer left once it is saved.
/// The host prints it, so it holds no worker id, and a restart leaves it where it is.
sealed interface HostDrawing {
  /// The person is placing points for `draft`.
  ///
  /// @param heightOf the box whose height alone is changing, or null when the whole shape is drawn
  /// @param returnTo the offer a cancelled height change goes back to, or null when it started from
  ///   somewhere else
  record Open(ToolSession.HostDraft draft, List<Point> heightOf, HeightOffer returnTo)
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
  }

  /// The drawing was handed to its print while the connection had lifetime `connection`. Only the
  /// host can report whether it was saved.
  record Saving(Open drawing, long connection) implements HostDrawing {}

  /// A redrawn box was saved at `footprint`, and its height can still change.
  record HeightOffer(ToolSession.HostDraft draft, List<Point> footprint) implements HostDrawing {
    public HeightOffer {
      footprint = List.copyOf(footprint);
    }
  }

  /// The drawing being placed or saved, or null once only an offer is left.
  default Open open() {
    return switch (this) {
      case Open open -> open;
      case Saving saving -> saving.drawing();
      case HeightOffer offer -> null;
    };
  }
}
