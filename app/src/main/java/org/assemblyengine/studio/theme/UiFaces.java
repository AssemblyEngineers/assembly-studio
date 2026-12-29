package org.assemblyengine.studio.theme;

import java.awt.Font;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;

/// Finds a face between regular and bold for the interface font's titles.
///
/// Java knows two styles, so a title asked for in the 600 weight comes out in the full bold. On
/// macOS the interface font is Helvetica Neue, whose bold is much heavier than its regular and sets
/// tight at 13 px, so every pane title shouted over the content under it. The family has a medium
/// face, which can be asked for by its own name.
final class UiFaces {
  private static final Map<String, String> MEDIUM =
      Map.of("Helvetica Neue", "HelveticaNeue-Medium");
  private static final Map<String, Boolean> INSTALLED = new ConcurrentHashMap<>();

  private UiFaces() {}

  /// The medium face at the size of `regular`, or null when its family has none here.
  static @Nullable Font semibold(Font regular) {
    var name = MEDIUM.get(regular.getFamily());
    if (name == null || !INSTALLED.computeIfAbsent(name, UiFaces::installed)) return null;
    return new Font(name, Font.PLAIN, regular.getSize()).deriveFont(regular.getSize2D());
  }

  // An unknown name does not fail. It gives the Dialog face, whose own name then differs.
  private static boolean installed(String name) {
    return new Font(name, Font.PLAIN, 12).getPSName().equals(name);
  }
}
