package org.assemblyengine.studio.theme;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.awt.Font;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;

class UiFacesTest {
  @Test
  void aFamilyWithNoKnownMediumFaceFallsBack() {
    assertNull(UiFaces.semibold(new Font(Font.DIALOG, Font.PLAIN, 13)));
  }

  @Test
  void aMediumFaceKeepsTheSizeAndIsNotMadeBoldAgain() {
    var regular = new Font("Helvetica Neue", Font.PLAIN, 13);
    var medium = UiFaces.semibold(regular);
    // The family is only on macOS. Elsewhere the title keeps the family's own bold.
    if (medium == null) return;
    assertEquals("HelveticaNeue-Medium", medium.getPSName());
    assertEquals(13, medium.getSize());
    assertFalse(medium.isBold(), "Java would embolden the medium face a second time");
  }

  @Test
  void titlesKeepTheSizeTheirTokenGives() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      assertEquals(
          Tokens.get().type("ui-title").size(), StudioTheme.font("ui-title").getSize2D(), 0.01);
    });
  }
}
