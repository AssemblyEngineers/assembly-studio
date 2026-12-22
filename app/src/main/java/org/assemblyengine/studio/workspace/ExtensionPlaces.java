package org.assemblyengine.studio.workspace;

import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.JComponent;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.workspace.dock.DockHost;
import org.assemblyengine.studio.workspace.dock.PaneRegistry;
import org.assemblyengine.studio.workspace.drawing.ExtensionCommand;

/// The places in a window where loaded modules' contributions appear. Each is the owner that shows
/// them, or the one thing the presentation asks of it.
///
/// @param toolbar where a module's toolbar groups appear
/// @param sections where a module's Inspector sections appear
/// @param overlays where a module's viewport overlays are drawn
/// @param profiles where a module's profiles are listed
/// @param panes where a module's panes are listed
/// @param dock shows a module's pane
/// @param kits opens the kit files a module's format reads, made when first asked for
/// @param toolCommands the drawing tool with an id as the toolbar shows it, or null
/// @param problems reports a failure the person can retry, as the window reports its own
record ExtensionPlaces(
    WorkspaceToolbar toolbar,
    Sections sections,
    Overlays overlays,
    Profiles profiles,
    PaneRegistry panes,
    DockHost dock,
    Supplier<KitPanes> kits,
    Function<String, ExtensionCommand> toolCommands,
    Problems problems) {

  /// Adds a module's section to the Inspector until the registration closes.
  interface Sections {
    /// @param order the module's place among the loaded modules, which a section added late keeps
    Registration add(
        String id,
        String componentId,
        int order,
        String title,
        JComponent section,
        boolean state,
        boolean message);
  }

  /// Draws a module's overlay over the scene until the registration closes.
  interface Overlays {
    /// @param order the module's place among the loaded modules, which an overlay added late keeps
    /// @param guard runs the module's pick callbacks inside the boundary for calls into it
    Registration add(
        String component,
        int order,
        String id,
        Supplier<Viewport.Overlay> overlay,
        Consumer<Runnable> guard);
  }

  /// Lists a module's profile until the registration closes.
  interface Profiles {
    Registration add(String id, ProfileSource source);
  }

  /// Reports a failure the person can retry.
  interface Problems {
    void report(String key, String title, String headline, Throwable failure, Runnable retry);
  }
}
