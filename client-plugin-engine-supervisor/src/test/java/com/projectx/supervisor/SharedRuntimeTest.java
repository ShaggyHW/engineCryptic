package com.projectx.supervisor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SharedRuntimeTest {
    @TempDir
    Path home;

    @Test
    void theNativeBackedLibrariesAndWhatTheyNeedAreShared() {
        assertTrue(SharedRuntime.isShared("kotlin/jvm/functions/Function0.class"));
        assertTrue(SharedRuntime.isShared("kotlinx/coroutines/Dispatchers.class"));
        assertTrue(SharedRuntime.isShared("org/jetbrains/skia/impl/Managed.class"));
        assertTrue(SharedRuntime.isShared("org/sqlite/native/Windows/x86_64/sqlitejdbc.dll"));
        assertTrue(SharedRuntime.isShared("ai/onnxruntime/OrtEnvironment.class"));
        assertTrue(SharedRuntime.isShared("skiko-windows-x64.dll"));
        assertTrue(SharedRuntime.isShared("icudtl.dat"));
        assertTrue(SharedRuntime.isShared("META-INF/kotlinx-coroutines-core.kotlin_module"));
    }

    @Test
    void theEngineAndEverythingElseReloadWithIt() {
        assertFalse(SharedRuntime.isShared("com/projectx/game/bootstrap/Bootstrap.class"));
        assertFalse(SharedRuntime.isShared("androidx/compose/runtime/Recomposer.class"));
        assertFalse(SharedRuntime.isShared("offsets/windows-x86_64-952-4.json"));
        assertFalse(SharedRuntime.isShared("META-INF/MANIFEST.MF"));
        assertFalse(SharedRuntime.isShared("META-INF/versions/9/kotlin/Unit.kotlin_module"));
    }

    @Test
    void aServiceFileKeepsOnlyImplementationsTheSharedLoaderCanReach() {
        String services = "# the platform's dispatchers\nkotlinx.coroutines.swing.SwingDispatcherFactory\ncom.projectx.SomeFactory\n\n";
        assertEquals("kotlinx.coroutines.swing.SwingDispatcherFactory\n", SharedRuntime.sharedServices(services));
        assertEquals("", SharedRuntime.sharedServices("com.projectx.OnlyEngine\n"));
    }

    @Test
    void anEngineWithTheSameLibrariesReusesTheLoader() throws IOException {
        String userHome = System.getProperty("user.home");
        System.setProperty("user.home", home.toString());
        try {
            File first = jar("first.jar", "com/projectx/A.class");
            File second = jar("second.jar", "com/projectx/B.class");
            ClassLoader system = ClassLoader.getSystemClassLoader();
            ClassLoader shared = SharedRuntime.parentFor(first, system);
            assertTrue(shared != system, "the libraries get a loader of their own");
            assertSame(shared, SharedRuntime.parentFor(second, system), "only the engine's own classes changed");
            assertTrue(shared.getResource("kotlin/Unit.class") != null);
            assertTrue(shared.getResource("com/projectx/A.class") == null, "engine classes stay in the engine loader");
            ((URLClassLoader) shared).close();
        } finally {
            System.setProperty("user.home", userHome);
        }
    }

    private File jar(String name, String engineClass) throws IOException {
        Path path = home.resolve(name);
        try (OutputStream file = Files.newOutputStream(path); ZipOutputStream out = new ZipOutputStream(file)) {
            for (String entry : new String[] {"kotlin/Unit.class", "skiko-windows-x64.dll", engineClass}) {
                out.putNextEntry(new ZipEntry(entry));
                out.write(entry.getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return path.toFile();
    }
}
