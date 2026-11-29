package io.unifiedtv.preview;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.Supplier;

/**
 * Reading a whole stream into memory, within a limit: the one copy of the loop every network answer, bundled list and
 * saved file used. A stream longer than {@code limit} bytes fails as soon as it passes it, with the caller's own words
 * or exception; exactly {@code limit} bytes is still read. Nothing here closes the stream: the caller's try-with-resources
 * does, as before. Text is always UTF-8 (malformed bytes become U+FFFD, as {@code new String} and
 * {@code ByteArrayOutputStream.toString("UTF-8")} did).
 */
final class Streams {
    private Streams() {}

    /** No limit: for the app's own files and assets, which were always read whole. */
    static final long UNLIMITED = Long.MAX_VALUE;

    /** Every byte of {@code in}, or an {@link IOException} with {@code tooBigMessage} (null: none) past {@code limit}. */
    static byte[] read(InputStream in, long limit, String tooBigMessage) throws IOException {
        return read(in, limit, () -> new IOException(tooBigMessage));
    }

    /** Every byte of {@code in}, or {@code tooBig}'s exception past {@code limit}. */
    static <E extends Exception> byte[] read(InputStream in, long limit, Supplier<E> tooBig) throws IOException, E {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] b = new byte[16384];
        long total = 0;
        int n;
        while ((n = in.read(b)) != -1) {
            total += n;
            if (total > limit) throw tooBig.get();
            out.write(b, 0, n);
        }
        return out.toByteArray();
    }

    /** Every byte of {@code in}, without a limit. */
    static byte[] read(InputStream in) throws IOException { return read(in, UNLIMITED, (String) null); }

    /** {@link #read(InputStream, long, String)} as UTF-8 text. */
    static String text(InputStream in, long limit, String tooBigMessage) throws IOException {
        return new String(read(in, limit, tooBigMessage), StandardCharsets.UTF_8);
    }

    /** All of {@code in} as UTF-8 text, without a limit. */
    static String text(InputStream in) throws IOException { return new String(read(in), StandardCharsets.UTF_8); }

    /**
     * The first {@code max} bytes of {@code in} (fewer if it ends first) as UTF-8 text; the rest is never read. For error
     * bodies that are only looked at, never kept.
     */
    static String head(InputStream in, int max) throws IOException {
        byte[] b = new byte[max];
        int total = 0, n;
        while (total < b.length && (n = in.read(b, total, b.length - total)) != -1) total += n;
        return new String(b, 0, total, StandardCharsets.UTF_8);
    }
}
