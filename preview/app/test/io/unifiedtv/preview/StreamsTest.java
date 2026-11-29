package io.unifiedtv.preview;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Streams: the one bounded read every network answer and saved file uses, with each caller's own limit and words. */
public class StreamsTest {
    /** A stream that hands out at most {@code step} bytes a read, as a slow network does. */
    private static InputStream trickle(byte[] data, int step) {
        return new ByteArrayInputStream(data) {
            @Override public synchronized int read(byte[] b, int off, int len) { return super.read(b, off, Math.min(len, step)); }
        };
    }
    private static byte[] bytes(int n) { byte[] b = new byte[n]; for (int i = 0; i < n; i++) b[i] = (byte) i; return b; }

    @Test public void readsEverythingUpToAndIncludingTheLimit() throws Exception {
        byte[] data = bytes(100_000);
        assertArrayEquals(data, Streams.read(trickle(data, 777), 100_000, "too big"));
        assertArrayEquals(new byte[0], Streams.read(new ByteArrayInputStream(new byte[0]), 0, "too big"));
    }

    @Test public void oneBytePastTheLimitFailsWithTheCallersWords() {
        IOException e = assertThrows(IOException.class, () -> Streams.read(trickle(bytes(4097), 1000), 4096, "Response too large"));
        assertEquals(IOException.class, e.getClass());
        assertEquals("Response too large", e.getMessage());
        IOException plain = assertThrows(IOException.class, () -> Streams.read(new ByteArrayInputStream(bytes(10)), 9, IOException::new));
        assertNull("a caller that gave no words still gets none", plain.getMessage());
    }

    @Test public void stopsReadingOnceTheLimitIsPassed() {
        int[] served = {0};
        InputStream endless = new InputStream() {
            @Override public int read() { served[0]++; return 1; }
            @Override public int read(byte[] b, int off, int len) { Arrays.fill(b, off, off + len, (byte) 1); served[0] += len; return len; }
        };
        assertThrows(IOException.class, () -> Streams.read(endless, 1_000_000, "too big"));
        assertTrue("not read to the end", served[0] < 1_100_000);
    }

    @Test public void theCallersOwnExceptionTypeIsKept() {
        DlnaClient.Failure f = assertThrows(DlnaClient.Failure.class,
                () -> Streams.read(new ByteArrayInputStream(bytes(11)), 10, () -> new DlnaClient.Failure(DlnaClient.Failure.SERVER)));
        assertEquals(DlnaClient.Failure.SERVER, f.kind);
    }

    @Test public void unlimitedReadsTakeEverything() throws Exception {
        byte[] big = bytes(5 * 1024 * 1024 + 3);
        assertArrayEquals(big, Streams.read(trickle(big, 65536)));
        assertEquals("héllo · wörld", Streams.text(new ByteArrayInputStream("héllo · wörld".getBytes(StandardCharsets.UTF_8))));
    }

    @Test public void textIsUtf8WithinTheLimit() throws Exception {
        byte[] words = "Kitchen “Echo”".getBytes(StandardCharsets.UTF_8);
        assertEquals("Kitchen “Echo”", Streams.text(new ByteArrayInputStream(words), words.length, "too big"));
        assertThrows(IOException.class, () -> Streams.text(new ByteArrayInputStream(words), words.length - 1, "too big"));
        assertEquals("malformed bytes become U+FFFD, as before", "a�b", Streams.text(new ByteArrayInputStream(new byte[]{'a', (byte) 0xff, 'b'})));
    }

    @Test public void headReadsOnlyTheStart() throws Exception {
        byte[] body = new byte[10_000]; Arrays.fill(body, (byte) 'x'); body[0] = 'p';
        InputStream in = trickle(body, 300);
        String start = Streams.head(in, 4096);
        assertEquals(4096, start.length());
        assertEquals('p', start.charAt(0));
        assertEquals("the rest is left unread", 10_000 - 4096, in.available());
        assertEquals("short", Streams.head(new ByteArrayInputStream("short".getBytes(StandardCharsets.UTF_8)), 4096));
    }
}
