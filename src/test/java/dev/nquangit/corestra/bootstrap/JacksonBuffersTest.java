package dev.nquangit.corestra.bootstrap;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.lang.ref.WeakReference;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Loads the extension in a class loader of its own, as Burp does, and checks that a thread of Burp's does not keep it alive. */
class JacksonBuffersTest {
    @Test void aThreadThatParsedJsonDoesNotKeepAnUnloadedExtensionInMemory() throws Exception {
        try (ExecutorService burpThread = Executors.newSingleThreadExecutor()) {
            WeakReference<ClassLoader> old = loadUseUnload(burpThread);
            burpThread.submit(() -> { }).get(); // the thread lives on and has let go of the last task
            for (int i = 0; i < 40 && old.get() != null; i++) {
                System.gc();
                Thread.sleep(50);
            }
            assertNull(old.get(), "the old copy is still in memory");
        }
    }

    private static WeakReference<ClassLoader> loadUseUnload(ExecutorService burpThread) throws Exception {
        String[] path = System.getProperty("java.class.path").split(File.pathSeparator);
        URL[] urls = new URL[path.length];
        for (int i = 0; i < path.length; i++) urls[i] = new File(path[i]).toURI().toURL();
        try (URLClassLoader extension = new URLClassLoader(urls, ClassLoader.getPlatformClassLoader())) {
            Class.forName("dev.nquangit.corestra.CorestraExtension", true, extension);
            burpThread.submit(() -> {
                Class<?> mapper = extension.loadClass("com.fasterxml.jackson.databind.ObjectMapper");
                return mapper.getMethod("readTree", String.class).invoke(mapper.getConstructor().newInstance(), "{\"a\":1}").toString();
            }).get();
            int freed = (int) extension.loadClass("dev.nquangit.corestra.bootstrap.JacksonBuffers").getMethod("release").invoke(null);
            assertTrue(freed > 0, "Jackson was loaded before its buffers were tracked: " + freed);
            return new WeakReference<>(extension);
        }
    }
}
