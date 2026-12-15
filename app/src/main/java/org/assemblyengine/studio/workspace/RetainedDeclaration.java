package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import org.assemblyengine.studio.lsp.LanguageServer;

/// A declaration and its identity in the engine binding that resolved its name.
record RetainedDeclaration(LanguageServer.Element element, LanguageServer.ElementKey key) {
  Path file() {
    return Path.of(key.path());
  }

  static RetainedDeclaration find(LanguageServer lsp, String name, Path source) {
    var key = lsp.retainedTarget(name).orElse(null);
    if (key == null || source != null && !source.equals(Path.of(key.path()))) return null;
    for (var element : lsp.elements()) {
      if (element.name().equals(name)
          && element.path().equals(key.path())
          && element.first() == key.line()
          && element.firstCharacter() == key.character()
          && lsp.retainedTarget(name).filter(key::equals).isPresent()) {
        return new RetainedDeclaration(element, key);
      }
    }
    return null;
  }

  boolean sameDeclarationSpan(RetainedDeclaration current) {
    return current != null
        && key.path().equals(current.key().path())
        && key.line() == current.key().line()
        && key.character() == current.key().character()
        && element.name().equals(current.element().name())
        && element.kind().equals(current.element().kind())
        && element.component().equals(current.element().component())
        && element.last() == current.element().last()
        && element.endCharacter() == current.element().endCharacter();
  }
}
