package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Path;
import java.util.function.ToIntFunction;
import org.junit.jupiter.api.Test;

/// The home folder is a synthetic one given to [DisplayPath#of(Path, Path)], never the account's.
class DisplayPathTest {
  private static final Path HOME = Path.of("/home/tester").toAbsolutePath();
  private static final String SEPARATOR = File.separator;
  // One unit per character keeps the widths readable without a font.
  private static final ToIntFunction<String> CHARS = String::length;

  @Test
  void aPathUnderHomeStartsWithTilde() {
    var site = HOME.resolve("Developer").resolve("site");
    assertEquals("~" + SEPARATOR + "Developer" + SEPARATOR + "site", DisplayPath.of(site, HOME));
  }

  @Test
  void homeItselfIsTilde() {
    assertEquals("~", DisplayPath.of(HOME, HOME));
  }

  @Test
  void aPathOutsideHomeIsUnchanged() {
    var outside = Path.of("/srv/sites/harbor").toAbsolutePath();
    assertEquals(outside.toString(), DisplayPath.of(outside, HOME));
  }

  @Test
  void aSiblingWhoseNameStartsWithTheHomeFolderNameIsUnchanged() {
    var sibling = Path.of("/home/tester2/site").toAbsolutePath();
    assertEquals(sibling.toString(), DisplayPath.of(sibling, HOME));
  }

  @Test
  void aRootHomeShortensNothing() {
    var site = Path.of("/sites/harbor").toAbsolutePath();
    assertEquals(site.toString(), DisplayPath.of(site, site.getRoot()));
  }

  @Test
  void textThatFitsIsNotElided() {
    var text = path("~", "sites", "harbor");
    assertEquals(text, DisplayPath.elideMiddle(text, CHARS, text.length()));
  }

  @Test
  void elisionCutsTheMiddleAndKeepsTheFolderNameWhole() {
    var text = path("~", "Developer", "Engineers", "studio", "sites", "northern_harbor");
    int available = 24;
    var elided = DisplayPath.elideMiddle(text, CHARS, available);
    assertEquals(available, elided.length());
    assertTrue(elided.startsWith("~" + SEPARATOR), elided);
    assertTrue(elided.endsWith("…" + SEPARATOR + "northern_harbor"), elided);
  }

  @Test
  void aFolderNameWiderThanTheSpaceStaysWhole() {
    var text = path("~", "sites", "northern_harbor_regeneration");
    assertEquals(
        "…" + SEPARATOR + "northern_harbor_regeneration", DisplayPath.elideMiddle(text, CHARS, 10));
  }

  private static String path(String... names) {
    return String.join(SEPARATOR, names);
  }
}
