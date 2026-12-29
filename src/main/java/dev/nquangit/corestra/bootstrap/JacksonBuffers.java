package dev.nquangit.corestra.bootstrap;

import com.fasterxml.jackson.core.util.BufferRecyclers;

/**
 * Lets go of the buffers Jackson keeps in every thread that parsed something. Burp's own threads outlive the extension, so
 * without this each reload left the whole old copy of Corestra in memory for hours.
 */
public final class JacksonBuffers {
    private JacksonBuffers() {
    }

    /** Call before anything uses Jackson: it reads the switch once, when its class loads. */
    public static void track() {
        String key = BufferRecyclers.SYSTEM_PROPERTY_TRACK_REUSABLE_BUFFERS; // a constant: does not load the class yet
        String before = System.getProperty(key);
        System.setProperty(key, "true");
        try {
            BufferRecyclers.getBufferRecycler();
        } finally { // other extensions have their own Jackson: leave them as they were
            if (before == null) System.clearProperty(key);
            else System.setProperty(key, before);
        }
    }

    /** The last step of unloading; returns how many buffers were freed, -1 when they were not tracked. */
    public static int release() {
        return BufferRecyclers.releaseBuffers();
    }
}
