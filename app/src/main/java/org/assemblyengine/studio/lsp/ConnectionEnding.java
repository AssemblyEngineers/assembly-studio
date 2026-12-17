package org.assemblyengine.studio.lsp;

/// Why a connection to `ae serve` ended with requests still unanswered. Each such request reaches
/// its caller as a [LiveLanguageServer.RequestFailure] that names the ending, never as a reply from
/// another connection.
public enum ConnectionEnding {
  /// Studio started a new process in its place, on a restart or a change of site inputs.
  REPLACED("The engine restarted before it could finish."),
  /// The process ended by itself, or Studio ended it after a broken message.
  EXITED("The engine stopped before it could finish."),
  /// Studio closed the connection, as when a window closes.
  CLOSED("The engine closed before it could finish.");

  private final String sentence;

  ConnectionEnding(String sentence) {
    this.sentence = sentence;
  }

  /// What a person is told about a request that ended this way.
  public String sentence() {
    return sentence;
  }
}
