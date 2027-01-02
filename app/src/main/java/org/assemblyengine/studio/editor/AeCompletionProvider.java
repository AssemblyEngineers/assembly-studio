package org.assemblyengine.studio.editor;

import java.awt.Component;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Html;
import org.fife.ui.autocomplete.BasicCompletion;
import org.fife.ui.autocomplete.Completion;
import org.fife.ui.autocomplete.DefaultCompletionProvider;
import org.jspecify.annotations.Nullable;

/// Completion from the language server.
///
/// It offers block types at the top level, the members of the enclosing element's kind not yet set,
/// and element names for an element member. When the server has nothing to offer yet, the popup
/// says why instead of offering stale members.
final class AeCompletionProvider extends DefaultCompletionProvider {
  private final LanguageServer lsp;
  private final Path file;
  private LanguageServer.@Nullable Completions supplied;
  private boolean asynchronous;

  AeCompletionProvider(LanguageServer lsp, Path file) {
    this.lsp = lsp;
    this.file = file;
    setAutoActivationRules(true, null);
  }

  @Override
  protected List<Completion> getCompletionsImpl(JTextComponent comp) {
    // The popup re-queries its provider on caret movement and when it is repositioned.
    // The library sorts even an empty result in place.
    if (asynchronous && supplied == null) return new ArrayList<>();
    var entered = getAlreadyEnteredText(comp);
    var result =
        supplied != null ? supplied : lsp.complete(file, comp.getText(), comp.getCaretPosition());
    var completions = new ArrayList<Completion>();

    if (result.items().isEmpty() && result.note() != null) {
      completions.add(new Note(this, entered, result.note()));
      return completions;
    }

    for (var item : result.items()) {
      if (item.insert().startsWith(entered)) {
        // The popup sorts by descending relevance, then alphabetically for ties.
        var choice = new Item(this, item);
        choice.setRelevance(result.items().size() - completions.size());
        completions.add(choice);
      }
    }
    return completions;
  }

  void invalidate() {
    supplied = null;
  }

  void useAsyncReplies() {
    asynchronous = true;
    invalidate();
  }

  void supplied(LanguageServer.Completions result) {
    supplied = result;
  }

  /// A completion the server offered.
  static final class Item extends BasicCompletion {
    private final LanguageServer.Completion offered;

    Item(DefaultCompletionProvider provider, LanguageServer.Completion offered) {
      super(provider, offered.insert(), offered.detail(), summary(offered));
      this.offered = offered;
    }

    /// The HTML for the description window beside the list.
    private static String summary(LanguageServer.Completion offered) {
      var secondary = StudioTheme.hex("text-secondary");
      var muted = StudioTheme.hex("text-muted");
      // Every server string is escaped: a detail such as `list<block>` would otherwise be read
      // as a tag and vanish.
      var html =
          new StringBuilder("<html><body style='padding: ")
              .append(StudioTheme.px("space-6"))
              .append("px'><b><code>")
              .append(Html.escape(offered.label()))
              .append("</code></b>");
      if (!offered.detail().isBlank()) html.append(" · ").append(Html.escape(offered.detail()));
      if (!offered.doc().isBlank()) {
        html.append("<p style='color: ")
            .append(secondary)
            .append("'>")
            .append(Html.escape(offered.doc()).replace("\n", "<br>"))
            .append("</p>");
      }
      if (!offered.source().isBlank()) {
        html.append("<p style='color: ")
            .append(muted)
            .append("'>From ")
            .append(Html.escape(offered.source()))
            .append("</p>");
      }
      return html.append("</body></html>").toString();
    }
  }

  /// Why there is nothing to complete, shown in the popup; choosing it changes no text.
  ///
  /// The entered text is the completion's replacement text, so choosing the note puts back exactly
  /// what was there.
  static final class Note extends BasicCompletion {
    private final String note;

    Note(DefaultCompletionProvider provider, String entered, String note) {
      super(provider, entered);
      this.note = note;
    }
  }

  /// Renders each row of the popup: the name in the member color, then its type or kind in
  /// secondary text. A note renders as its message alone.
  static final class Renderer extends DefaultListCellRenderer {
    @Override
    public Component getListCellRendererComponent(
        JList<?> list, Object value, int index, boolean selected, boolean focus) {
      var label = (JLabel) super.getListCellRendererComponent(list, "", index, selected, false);
      int padding = StudioTheme.px("space-8");
      label.setBorder(BorderFactory.createEmptyBorder(0, padding, 0, padding));

      var secondary = StudioTheme.hex(selected ? "text-primary" : "text-secondary");
      if (value instanceof Note note) {
        label.setText(
            "<html><span style='color: "
                + secondary
                + "'>"
                + Html.escape(note.note)
                + "</span></html>");
      } else if (value instanceof Item item) {
        label.setText(itemHtml(item.offered, secondary, selected));
      }
      return label;
    }

    private static String itemHtml(
        LanguageServer.Completion offered, String secondary, boolean selected) {
      var member = StudioTheme.hex(selected ? "text-primary" : "syn-member");
      String mark = offered.required() ? " *" : "";
      String detail =
          offered.detail().isBlank() ? "" : "&nbsp;&nbsp;" + Html.escape(offered.detail());
      return "<html><code style='color: "
          + member
          + "'>"
          + Html.escape(offered.label())
          + mark
          + "</code><span style='color: "
          + secondary
          + "'>"
          + detail
          + "</span></html>";
    }
  }
}
