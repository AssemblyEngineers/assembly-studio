package org.assemblyengine.studio.workspace;

import org.assemblyengine.studio.lsp.LanguageServer.State;

/// Why the Site tree has nothing to list under its design files, or null when it has rows to show.
/// Each case names a different next step, so none stands in for another.
enum SiteStatus {
  /// The site folder holds no file Studio can open.
  NO_FILES("This site has no files yet.", true),
  /// Files exist but none is a design file, so no elements can exist.
  NO_DESIGN("This site has no design file yet. Elements appear here once one exists.", true),
  /// The engine is starting, so an empty list says nothing about the design.
  LOADING("Loading the design. Elements appear here when the engine is ready.", false),
  /// The engine is not running and listed nothing before it stopped.
  ENGINE_OFF(
      "No elements to list. The engine is not running, so Studio cannot read the design.", false),
  /// The engine is up but a finding may be keeping the check from listing elements.
  BLOCKED("No elements to list. A finding in the design may be stopping the check.", false),
  /// The engine checked the design and found no elements in it.
  NO_ELEMENTS("The design has no elements yet.", false);

  private final String text;
  private final boolean offersNewFile;

  SiteStatus(String text, boolean offersNewFile) {
    this.text = text;
    this.offersNewFile = offersNewFile;
  }

  String text() {
    return text;
  }

  /// Whether creating a design file is the way forward.
  boolean offersNewFile() {
    return offersNewFile;
  }

  /// @param hasElements whether any design file has an element or declaration row, including ones
  ///   the engine listed before it restarted
  static SiteStatus of(boolean hasFiles, boolean hasDesigns, boolean hasElements, State engine) {
    if (!hasFiles) return NO_FILES;
    if (!hasDesigns) return NO_DESIGN;
    if (hasElements) return null;
    return switch (engine) {
      case RELOADING -> LOADING;
      case STOPPED, UNAVAILABLE -> ENGINE_OFF;
      case PAUSED -> BLOCKED;
      case READY -> NO_ELEMENTS;
    };
  }
}
