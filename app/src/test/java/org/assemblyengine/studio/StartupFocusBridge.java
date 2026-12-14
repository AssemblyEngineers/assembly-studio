package org.assemblyengine.studio;

import java.nio.file.Path;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.settings.StudioPreferences;

public final class StartupFocusBridge {
  private StartupFocusBridge() {}

  public static void open(Path root, StudioPreferences preferences) {
    MenuBars.installNativeAppMenu();
    var screens = new Screens(root, preferences, () -> {});
    screens.installWelcomeReturn();
    screens.showStartupSites();
  }
}
