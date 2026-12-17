package org.assemblyengine.studio.workspace;

import java.awt.BorderLayout;
import java.util.Objects;
import javax.swing.JPanel;
import org.assemblyengine.studio.cli.EngineOutcome;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.StudioPanel;

/// Builder-facing messages and disclosed engine details for New site from a server.
final class StartProblems {
  static final String SITE_FOLDER_CHANGED =
      "The site folder changed. Restore the original folder or start again with a different folder.";

  private StartProblems() {}

  /// Whether the Engine refused because the server's sync mod is older than the Engine needs
  /// (`AE6018` with the cause `too_old`).
  static boolean tooOld(EngineOutcome<?> outcome) {
    return outcome instanceof EngineOutcome.Refused<?> refused && refused.has("AE6018", "too_old");
  }

  /// The engine has no fallback for a mod that speaks an older protocol.
  static String tooOldText() {
    return "The sync mod on this server is too old to fetch from. Update the sync mod on the server"
        + " to the version that ships with this engine. Restart the server, then run this step again.";
  }

  /// Sentences for an outcome that is not a finished run.
  static String describe(EngineOutcome<?> outcome) {
    return switch (outcome) {
      case EngineOutcome.Done<?> done -> "";
      case EngineOutcome.NotRun<?> notRun -> notRun.problem();
      case EngineOutcome.Stopped<?> stopped -> stopped.problem();
      case EngineOutcome.Invalid<?> invalid ->
          "Studio couldn’t read what the command printed, so it can’t tell how it went.";
      case EngineOutcome.Failed<?> failed ->
          failed.message().contains("ConnectException")
              ? "Studio couldn’t reach the server. Check that the server is running and that the"
                  + " port in servers.json is the one the sync mod listens on."
              : "The command couldn’t finish.";
      case EngineOutcome.Refused<?> refused ->
          refused.findings().stream()
              .map(finding -> hint(finding.code(), finding.cause()))
              .filter(Objects::nonNull)
              .findFirst()
              .orElse("The engine refused to continue.");
    };
  }

  static String details(EngineOutcome<?> outcome) {
    return switch (outcome) {
      case EngineOutcome.Done<?> done -> null;
      case EngineOutcome.NotRun<?> notRun -> notRun.details();
      case EngineOutcome.Stopped<?> stopped -> stopped.details();
      case EngineOutcome.Invalid<?> invalid ->
          invalid.details() == null
              ? invalid.reason()
              : invalid.reason() + "\n" + invalid.details();
      case EngineOutcome.Failed<?> failed ->
          failed.kind() + " " + failed.detail() + ": " + failed.message();
      case EngineOutcome.Refused<?> refused -> {
        var text = new StringBuilder();
        for (var finding : refused.findings()) {
          if (!text.isEmpty()) text.append('\n');
          text.append(finding.code())
              .append(' ')
              .append(finding.cause())
              .append(": ")
              .append(finding.message());
        }
        if (tooOld(outcome))
          text.append("\nThe command ae explain AE6018 prints the engine’s full explanation.");
        yield text.toString();
      }
    };
  }

  static JPanel detailSlot() {
    var slot = new StudioPanel(new BorderLayout());
    slot.setOpaque(false);
    slot.setVisible(false);
    return slot;
  }

  static void showDetails(JPanel slot, String name, String detail) {
    slot.removeAll();
    if (detail != null && !detail.isBlank()) slot.add(ProblemDetails.disclosure(name, detail));
    slot.setVisible(slot.getComponentCount() > 0);
  }

  private static String hint(String code, String cause) {
    return switch (code + " " + cause) {
      case "AE6018 too_new" ->
          "The sync mod is newer than this Engine. Update the Engine, since it keeps no fallback.";
      case "AE6001 unauthorized" ->
          "The key in servers.json is not the one the server is configured with. Edit the server and"
              + " enter its key again.";
      case "AE7020 wrong_game" ->
          "This client jar is for a different game version. Choose a jar that matches the server.";
      case "AE6001 unknown_dimension" -> "The server has no dimension of that id.";
      case "AE6001 too_many_chunks" -> "Choose a smaller region.";
      case "AE8002 site_not_listed" ->
          "The server’s entry in servers.json does not list this site’s folder.";
      case "AE8002 unknown" -> "servers.json has no server of that name.";
      default -> null;
    };
  }
}
