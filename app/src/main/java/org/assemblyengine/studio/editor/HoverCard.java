package org.assemblyengine.studio.editor;

import java.nio.file.Path;
import java.util.Optional;
import org.assemblyengine.studio.lsp.LanguageServer.CatalogEntry;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Html;

/// The hover card of a finding, as the HTML of a tooltip.
///
/// The severity and location come first; exact engine text stays in Details.
final class HoverCard {
  private HoverCard() {}

  /// Renders the card for a finding.
  ///
  /// @param diagnostic the finding to describe
  /// @param entry the engine's catalog entry for the finding's code, when the catalog has one;
  ///   without it the card stops after the message and location
  /// @param file the file the finding is in, shown with its line and column
  static String html(Diagnostic diagnostic, Optional<CatalogEntry> entry, Path file) {
    var card = new StringBuilder("<html><body style='width: 400px; padding: 4px'>");
    appendLabeled(card, 0, headline(diagnostic), "");
    appendLocation(card, diagnostic, file);
    if (!diagnostic.primaryLabel().isBlank()) appendLabeled(card, 4, "", diagnostic.primaryLabel());
    appendDetails(card, diagnostic);
    entry.ifPresent(catalogEntry -> appendCatalogText(card, catalogEntry));
    // The source card provides the same details when opened from the gutter.
    return card.append("</body></html>").toString();
  }

  static String headline(Diagnostic diagnostic) {
    return switch (diagnostic.severity()) {
      case 1 -> "Design error";
      case 2 -> "Design warning";
      default -> "Design finding";
    };
  }

  private static void appendDetails(StringBuilder card, Diagnostic diagnostic) {
    card.append("<div style='margin-top: 6px'><b>Details</b><br><code>")
        .append(Html.escape(diagnostic.code()));
    if (diagnostic.name() != null && !diagnostic.name().isBlank()) {
      card.append(' ').append(Html.escape(diagnostic.name()));
    }
    if (diagnostic.cause() != null) {
      card.append(" · ").append(Html.escape(diagnostic.cause()));
    }
    card.append("<br>").append(Html.escape(diagnostic.message())).append("</code></div>");
  }

  private static void appendCatalogText(StringBuilder card, CatalogEntry entry) {
    appendLabeled(card, 8, "What you can do:", entry.remedy());
    appendLabeled(card, 4, "Why:", firstSentence(entry.explanation()));
  }

  private static void appendLabeled(StringBuilder card, int marginTop, String label, String text) {
    var primary = StudioTheme.hex("text-primary");
    var secondary = StudioTheme.hex("text-secondary");

    card.append("<div style='margin-top: ")
        .append(marginTop)
        .append("px; color: ")
        .append(secondary)
        .append("'><b style='color: ")
        .append(primary)
        .append("'>")
        .append(label)
        .append("</b> ")
        .append(codeSpans(Html.escape(text)))
        .append("</div>");
  }

  /// The catalog's prose marks names such as `site.ae` with backticks, which a tooltip showed as
  /// they are. Each pair becomes code text. Details keeps the engine's exact message.
  static String codeSpans(String escaped) {
    return escaped.replaceAll("`([^`]+)`", "<code>$1</code>");
  }

  /// The file name with a one-based line and column, as editors write a location.
  private static void appendLocation(StringBuilder card, Diagnostic diagnostic, Path file) {
    card.append("<div style='margin-top: 8px; color: ")
        .append(StudioTheme.hex("text-muted"))
        .append("'><code>")
        .append(Html.escape(file.getFileName().toString()))
        .append(':')
        .append(diagnostic.line() + 1)
        .append(':')
        .append(diagnostic.start() + 1)
        .append("</code></div>");
  }

  /// The catalog explains at length; the card quotes only the opening sentence to stay short enough
  /// for a tooltip.
  private static String firstSentence(String text) {
    int dot = text.indexOf(". ");
    return dot < 0 ? text : text.substring(0, dot + 1);
  }
}
