package org.assemblyengine.studio.workspace;

/// Shared close and quit rules, evaluated again after every asynchronous save and after all windows
/// have answered. A world operation can require recovery even when its process has already exited.
record ClosePolicy(
    boolean formatting,
    boolean worldOperation,
    boolean acceptingSolve,
    boolean editingFiles,
    boolean savingKit) {
  enum Block {
    FORMAT,
    WORLD,
    SOLVE,
    DOCUMENT,
    KIT,
    CHANGED
  }

  Block closeBlock() {
    if (formatting) return Block.FORMAT;
    if (worldOperation) return Block.WORLD;
    if (acceptingSolve) return Block.SOLVE;
    if (editingFiles) return Block.DOCUMENT;
    if (savingKit) return Block.KIT;
    return null;
  }

  Block quitBlock(boolean approvedFilesUnchanged) {
    var block = closeBlock();
    if (block != null) return block;
    return approvedFilesUnchanged ? null : Block.CHANGED;
  }
}
