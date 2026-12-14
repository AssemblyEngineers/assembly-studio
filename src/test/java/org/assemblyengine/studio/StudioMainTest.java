package org.assemblyengine.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

class StudioMainTest {
  @Test
  void everyEntryPointUsesTheDesktopByDefault() {
    assertFalse(StudioMain.parse(new String[0]).classic());
    assertFalse(StudioMain.parse(new String[] {"--site", "Rail yard"}).classic());
    assertFalse(StudioMain.parse(new String[] {"--demo-site", "demo"}).classic());
  }

  @Test
  void classicIsAnExplicitChoiceAndKeepsTheOtherOptions() {
    var launch =
        StudioMain.parse(new String[] {"--classic", "--site", "Rail yard", "--theme", "light"});
    assertTrue(launch.classic());
    assertEquals(Path.of("Rail yard"), launch.site());
    assertEquals(Theme.LIGHT, launch.theme());
    assertThrows(
        IllegalArgumentException.class,
        () -> StudioMain.parse(new String[] {"--site", "one", "--classic", "--demo-site", "two"}));
  }
}
