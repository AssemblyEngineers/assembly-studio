package org.assemblyengine.studio.ui;

import java.util.Locale;

/// What Studio calls each thing a design does with a cell. The context menu of Top and Side, the
/// layer controls, the key and the command palette all read the words here. They keep clear of the
/// Engine's own terms, which mean little to someone who has not read its plan.
public final class CellRoleWords {
  public static final String WRITE = "Blocks to place";
  public static final String CLEAR = "Blocks to clear";
  public static final String ADOPT = "Blocks taken over from the world";
  public static final String HELD = "Cells the engine left alone";
  public static final String TAKEN = "Cells lost to a later element";
  public static final String CONFLICT = "Cells in conflict";

  private CellRoleWords() {}

  /// The words as they read after another word.
  public static String inSentence(String words) {
    return words.substring(0, 1).toLowerCase(Locale.ROOT) + words.substring(1);
  }
}
