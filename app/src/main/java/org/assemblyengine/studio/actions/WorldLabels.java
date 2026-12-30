package org.assemblyengine.studio.actions;

/// Action IDs and the default names stay stable. A folder picker accepts either layout, while an
/// open world has a specific assembly for design work.
public final class WorldLabels {
  private WorldLabels() {}

  public static String opening(StudioAction action) {
    return switch (action.id()) {
      case "file.open-site" -> "Open world or site…";
      case "file.open-recent-site" -> "Open recent folder";
      case "file.choose-recent-site" -> "Choose a recent folder…";
      case "file.locate-recent-site" -> "Locate recent folder…";
      case "file.retry-recent-site" -> "Retry recent folder";
      case "file.toggle-missing-sites" -> "Show or hide missing folders";
      case "file.remove-missing-site" -> "Remove missing folder";
      case "file.remove-missing-sites" -> "Remove all missing folders";
      case "app.reopen-sites" -> "Reopen worlds and sites at startup";
      default -> action.name();
    };
  }

  public static String workspace(StudioAction action) {
    return switch (action.id()) {
      case "view.site" -> "World";
      case "file.refresh-site" -> "Refresh world files";
      case "file.cancel-refresh" -> "Cancel world file refresh";
      case "file.show-in-site-tree" -> "Show in world tree";
      case "edit.format" -> "Format assembly…";
      case "view.zoom-reset" -> "Fit to assembly";
      case "language.trust" -> "Trust this world…";
      case "language.forget-trust" -> "Remove trust for this world";
      case "servers.add-site" -> "Add world to server…";
      case "inspector.resetToSite" -> "Reset to assembly value";
      case "inspector.addSiteSetting" -> "Add assembly setting…";
      case "inspector.removeSiteSetting" -> "Remove assembly setting";
      case "inspector.saveRequiredSiteSettings" -> "Save assembly settings";
      case "inspector.cancelRequiredSiteSettings" -> "Cancel assembly settings setup";
      default -> opening(action);
    };
  }
}
