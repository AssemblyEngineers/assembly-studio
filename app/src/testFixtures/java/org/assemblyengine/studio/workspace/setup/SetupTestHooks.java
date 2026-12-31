package org.assemblyengine.studio.workspace.setup;

import java.io.IOException;
import java.nio.file.Path;
import java.util.function.BiFunction;
import org.assemblyengine.studio.cli.ServerInfo;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.StudioPreferences;

/// Reaches the start package's package-private seams from tests in other packages, so the seams
/// stay out of the public surface the window uses.
public final class SetupTestHooks {
  private SetupTestHooks() {}

  public static ServerConfigurationPanel serverConfigurationPanel(StudioPreferences preferences) {
    return new ServerConfigurationPanel(preferences);
  }

  /// Writes the starter example's original geometry and returns how it sets a site's first view.
  public static BiFunction<SiteState, String, SiteState> createStarterExample(
      Path site, SiteState.Region region, ServerInfo.Dimension dimension) throws IOException {
    return StarterExample.create(site, region, dimension)::firstView;
  }
}
