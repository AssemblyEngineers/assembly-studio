package org.assemblyengine.studio.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.fife.ui.autocomplete.Completion;
import org.junit.jupiter.api.Test;

class AeCompletionProviderTest {
  @Test
  void thePopupCanRequeryBetweenAnEditAndTheNextReply() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var provider = new AeCompletionProvider(new UnavailableLanguageServer(), Path.of("test.ae"));
      provider.useAsyncReplies();
      var input = new JTextArea("p");
      input.setCaretPosition(1);
      provider.supplied(
          new LanguageServer.Completions(
              List.of(new LanguageServer.Completion("pitch", "", "", "")), null));
      assertEquals(1, provider.getCompletions(input).size());
      provider.invalidate();
      assertTrue(provider.getCompletions(input).isEmpty());
    });
  }

  @Test
  void popupPreservesFilteredOrderAndEscapesDisplayTextWithoutChangingInsertion() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var provider = new AeCompletionProvider(new UnavailableLanguageServer(), Path.of("test.ae"));
      var required =
          new LanguageServer.Completion(
              "zulu",
              "list<item>",
              "First & second\nNext <line>\n\nLast",
              "A & B",
              "Z <one>",
              true);
      var optional = new LanguageServer.Completion("zebra", "TEXT", "", "");
      var other = new LanguageServer.Completion("alpha", "", "", "");
      provider.supplied(new LanguageServer.Completions(List.of(required, other, optional), null));
      var input = new JTextArea("z");
      input.setCaretPosition(1);
      var items = provider.getCompletions(input);
      assertEquals(
          List.of("zulu", "zebra"), items.stream().map(Completion::getReplacementText).toList());
      assertTrue(row(items.get(0)).contains("Z &lt;one&gt; *"));
      assertFalse(row(items.get(1)).contains("*"));
      assertTrue(row(items.get(1)).contains("TEXT"));
      String summary = items.get(0).getSummary();
      assertTrue(summary.contains("list&lt;item&gt;"));
      assertTrue(summary.contains("First &amp; second<br>Next &lt;line&gt;<br><br>Last"));
      assertTrue(summary.contains("From A &amp; B"));
      assertFalse(items.get(1).getSummary().contains("<p"));
    });
  }

  private static String row(Completion item) {
    var renderer = new AeCompletionProvider.Renderer();
    var label =
        (JLabel) renderer.getListCellRendererComponent(new JList<>(), item, 0, false, false);
    return label.getText();
  }
}
