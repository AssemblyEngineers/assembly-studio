package org.assemblyengine.studio.actions;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import org.assemblyengine.studio.ui.DialogScaffold;

/// Studio's engine workflow and links to the public Engine reference.
final class EngineDocumentation {
  private static final String SOURCE =
      "https://github.com/AssemblyEngineers/assembly-engine/blob/main/";

  private static final List<DocumentationPanel.Source> SOURCES =
      List.of(
          new DocumentationPanel.Source("Engine overview", URI.create(SOURCE + "README.md")),
          new DocumentationPanel.Source(
              "Design language grammar", URI.create(SOURCE + "contracts/language.ebnf")),
          new DocumentationPanel.Source(
              "Engine file schemas",
              URI.create(
                  "https://github.com/AssemblyEngineers/assembly-engine/tree/main/contracts/schemas")));

  private EngineDocumentation() {}

  static DialogScaffold createPanel(Browser browser) {
    return DocumentationPanel.create(
        "Find the engine's commands and file formats.",
        "The engine reads your site and design files. Open a finding to go to its location when "
            + "it names a file and line.",
        "Studio starts the engine when you open a trusted site. It checks designs while you edit "
            + "and uses a world snapshot and block list to preview your site. "
            + "Commands that reach a server or change a world are shown before you run them. "
            + "Studio loads only an extension's Studio module, never its engine or authoring module.",
        "Engine documentation sources",
        "engineDocumentation",
        SOURCES,
        browser::open);
  }

  static List<DocumentationPanel.Source> sources() {
    return SOURCES;
  }

  static void openInBrowser(URI uri) throws IOException {
    DocumentationPanel.openInBrowser(uri);
  }

  @FunctionalInterface
  interface Browser {
    void open(URI uri) throws Exception;
  }
}
