package org.assemblyengine.studio.lsp;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/// A local site has no language server until the Engine integration is available.
public final class UnavailableLanguageServer implements LanguageServer {
  @Override
  public State state() {
    return State.UNAVAILABLE;
  }

  @Override
  public Runnable onChange(Runnable listener) {
    return () -> {};
  }

  @Override
  public List<Diagnostic> diagnostics() {
    return List.of();
  }

  @Override
  public List<PlanFinding> planFindings() {
    return List.of();
  }

  @Override
  public boolean planStale() {
    return false;
  }

  @Override
  public Optional<String> buffer(Path file) {
    return Optional.empty();
  }

  @Override
  public List<Element> elements() {
    return List.of();
  }

  @Override
  public Optional<ElementCells> elementCells(String element) {
    return Optional.empty();
  }

  @Override
  public boolean elementsStale() {
    return false;
  }

  @Override
  public Map<String, Integer> elementVersions() {
    return Map.of();
  }

  @Override
  public Map<String, Integer> fileVersions() {
    return Map.of();
  }

  @Override
  public List<Component> components() {
    return List.of();
  }

  @Override
  public List<Kind> kinds() {
    return List.of();
  }

  @Override
  public Optional<CatalogEntry> catalog(String code) {
    return Optional.empty();
  }

  @Override
  public List<Reload> reloads() {
    return List.of();
  }

  @Override
  public Optional<Exit> exit() {
    return Optional.empty();
  }

  @Override
  public Completions complete(Path file, String text, int offset) {
    return new Completions(List.of(), "Suggestions need a running engine.");
  }

  @Override
  public void restart() {}
}
