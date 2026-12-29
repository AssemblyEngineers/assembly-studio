package org.assemblyengine.studio.view3d;

import java.util.ArrayList;
import java.util.List;
import javax.swing.Timer;
import org.assemblyengine.studio.theme.Tokens;
import org.jspecify.annotations.Nullable;

/// The short lines the 3D view's readout carries after its numbers, and the order each mode says
/// them in.
///
/// A notice can lead: news about a gesture that just ended goes ahead of every other line, and of
/// the grip's own line, for as long as a finished event stays in the status bar. It leads only
/// while it is still the notice and its time has not run out. When the time runs out it clears the
/// notice unless a newer notice has replaced it, and then says so. Only the event thread uses it.
final class ReadoutNotes {
  private static final String[] RENDER = {"Render: saved images for the selected plan."};

  private final Timer leadTime;
  private String notice = "";
  private @Nullable String leading;
  // What the design layer says (stale, missing, hidden layers) and what the last pick found.
  private String design = "";
  private String pick = "";
  // What the plan and finding layers say, after the design's.
  private String layer = "";
  // What the slices say when a slice is cut short.
  private String slice = "";

  /// @param leadEnded runs when a leading notice's time runs out
  ReadoutNotes(Runnable leadEnded) {
    leadTime =
        new Timer(
            Tokens.get().millis("status-message-duration"),
            event -> {
              if (leading != null && leading.equals(notice)) notice = "";
              leading = null;
              leadEnded.run();
            });
    leadTime.setRepeats(false);
  }

  String notice() {
    return notice;
  }

  /// Replaces the notice, or clears it for null, and returns whether that ended a lead.
  boolean notice(@Nullable String text) {
    boolean led = leads();
    notice = text == null ? "" : text;
    return led && !leads();
  }

  /// Makes `text` the notice and lets it lead for the status bar's time.
  void lead(String text) {
    leading = text;
    leadTime.restart();
    notice(text);
  }

  boolean leads() {
    return leading != null && leading.equals(notice) && leadTime.isRunning();
  }

  void design(@Nullable String text) {
    design = text == null ? "" : text;
  }

  void pick(@Nullable String text) {
    pick = text == null ? "" : text;
  }

  void layer(@Nullable String text) {
    layer = text == null ? "" : text;
  }

  void slice(String text) {
    slice = text;
  }

  /// The 3D view's lines.
  ///
  /// @param guidance how to edit the selected path's grips, or empty
  /// @param pointed what the cell under the pointer adds, or empty
  /// @param cut the cutaway's line, or empty
  /// @param seeThrough the see-through setting's line, or empty
  String[] scene(String guidance, String pointed, String cut, String seeThrough) {
    return led(new String[] {guidance, pointed, pick, design, layer, notice, cut, seeThrough});
  }

  /// Top's and Side's lines. A planned cell, when one is selected, stands in for the last pick.
  ///
  /// @param planCell the selected planned cell's description, or null
  /// @param coordinates the slice's coordinates under the pointer, or empty
  String[] slice(String guidance, @Nullable String planCell, String coordinates, String pointed) {
    return led(
        new String[] {
          guidance,
          planCell == null ? "" : planCell,
          coordinates,
          pointed,
          slice,
          notice,
          design,
          planCell == null ? pick : ""
        });
  }

  String[] profile(String lines) {
    return led(new String[] {lines, notice});
  }

  String[] render() {
    return led(RENDER);
  }

  /// Stops the lead's clock for good.
  void close() {
    leadTime.stop();
  }

  // Never changes `parts`, which may be shared.
  private String[] led(String[] parts) {
    if (!leads()) return parts;
    var first = new ArrayList<String>(List.of(notice));
    for (var part : parts) if (!part.equals(notice)) first.add(part);
    return first.toArray(String[]::new);
  }
}
