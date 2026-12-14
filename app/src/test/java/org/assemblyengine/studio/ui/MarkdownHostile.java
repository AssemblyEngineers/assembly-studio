package org.assemblyengine.studio.ui;

import java.util.List;

/// The hostile replies of [MarkdownTest], for tests of what shows a reply in other packages.
public final class MarkdownHostile {
  private MarkdownHostile() {}

  public static List<String> replies() {
    return MarkdownTest.HOSTILE;
  }
}
