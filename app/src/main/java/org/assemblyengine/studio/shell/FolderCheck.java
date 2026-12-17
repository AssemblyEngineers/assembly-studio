package org.assemblyengine.studio.shell;

import java.util.concurrent.CompletableFuture;

/// A started look at one folder: its answer, and how to stop waiting for it.
///
/// Stopping abandons the answer. A read that is already running may still finish, and nobody
/// listens when it does.
record FolderCheck(CompletableFuture<Boolean> result, Runnable stop) {}
