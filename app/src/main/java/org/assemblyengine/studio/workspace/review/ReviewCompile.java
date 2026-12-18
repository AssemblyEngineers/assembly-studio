package org.assemblyengine.studio.workspace.review;

/// The retained binding that supplied live Review cells. Its identity belongs to the connection
/// that issued it, even if a later connection reports the same snapshot.
record ReviewCompile(long connection, String snapshot) {}
