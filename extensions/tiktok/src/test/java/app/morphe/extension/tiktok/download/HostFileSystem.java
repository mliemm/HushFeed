/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 */
package app.morphe.extension.tiktok.download;

import org.junit.Assume;

/**
 * The two things these tests ask of the host file system that Android's runtime does and a
 * Windows JVM does not. A test that needs one skips there rather than failing, since the code
 * under test is right on the phone either way.
 */
final class HostFileSystem {
    private static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");

    /** Android's AtomicFile renames its .new file over the committed one; Windows refuses. */
    static void assumeRenameOverACommittedFile() {
        Assume.assumeFalse("this host cannot rename over an existing file", WINDOWS);
    }

    /** Android's getCanonicalFile resolves a symbolic link; Windows returns the link's own path. */
    static void assumeCanonicalPathResolvesLinks() {
        Assume.assumeFalse("this host does not resolve a symbolic link in a canonical path", WINDOWS);
    }

    private HostFileSystem() {
    }
}
