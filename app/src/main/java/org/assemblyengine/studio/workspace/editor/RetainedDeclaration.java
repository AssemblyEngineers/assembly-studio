package org.assemblyengine.studio.workspace.editor;

import java.nio.file.Path;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.jspecify.annotations.Nullable;

/// A declaration and its identity in the engine binding that resolved its name.
public record RetainedDeclaration(LanguageServer.Element element, LanguageServer.ElementKey key) {
  public Path file() {
    return Path.of(key.path());
  }

  public static @Nullable RetainedDeclaration find(
      LanguageServer lsp, String name, @Nullable Path source) {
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

  public boolean sameDeclarationSpan(@Nullable RetainedDeclaration current) {
    return current != null && matches(current.element());
  }

  public boolean matches(LanguageServer.Element candidate) {
    return key.path().equals(candidate.path())
        && key.line() == candidate.first()
        && key.character() == candidate.firstCharacter()
        && element.name().equals(candidate.name())
        && element.kind().equals(candidate.kind())
        && element.component().equals(candidate.component())
        && element.last() == candidate.last()
        && element.endCharacter() == candidate.endCharacter();
  }
}
