package io.github.begoniahe.luakt.util;

/**
 * Loads the native {@code luakt} library.
 *
 * <p>
 * On Android the library is packaged inside the AAR and loaded with
 * {@link System#loadLibrary(String)}. On the host JVM during tests, the
 * library is resolved from {@code java.library.path}.
 * </p>
 */
public final class GlobalLibraryLoader {
    private GlobalLibraryLoader() {
    }

    /**
     * Loads the {@code luakt} native library.
     */
    public static void load() {
        System.loadLibrary("luakt");
    }
}
