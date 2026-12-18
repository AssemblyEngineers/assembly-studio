package org.assemblyengine.studio.workspace;

import java.util.function.BooleanSupplier;

/// A command an extension or the drawing tools put on the toolbar.
record ExtensionCommand(
    String id,
    String title,
    String description,
    String icon,
    String shortcut,
    BooleanSupplier active) {}
