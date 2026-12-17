package org.assemblyengine.studio.actions;

import java.net.URI;
import java.util.List;
import org.assemblyengine.studio.ui.DialogScaffold;

/// Explains how to read a finding and links to the public Engine catalog.
final class FindingDocumentation {
  private static final String SOURCE =
      "https://github.com/AssemblyEngineers/assembly-engine/blob/main/";

  private static final List<DocumentationPanel.Source> SOURCES =
      List.of(
          new DocumentationPanel.Source(
              "Finding codes and suggested fixes", URI.create(SOURCE + "contracts/findings.json")),
          new DocumentationPanel.Source(
              "Finding file format",
              URI.create(SOURCE + "contracts/schemas/findings.schema.json")));

  private FindingDocumentation() {}

  static DialogScaffold createPanel(DocumentationPanel.Browser browser) {
    return DocumentationPanel.create(
        "Find what the engine’s findings mean.",
        "A finding is an engine message about your design or a command result. When it names a "
            + "file and line, open the finding to go to that location. Use the code to look up its "
            + "meaning and any suggested fixes.",
        "Your engine may use different finding codes or messages than this reference.",
        "Finding documentation sources",
        "findingDocumentation",
        SOURCES,
        browser);
  }

  static List<DocumentationPanel.Source> sources() {
    return SOURCES;
  }
}
