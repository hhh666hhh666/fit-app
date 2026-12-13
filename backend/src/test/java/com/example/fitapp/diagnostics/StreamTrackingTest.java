package com.example.fitapp.diagnostics;

import com.example.fitapp.common.GlobalExceptionHandler;
import org.apache.catalina.connector.ClientAbortException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.AbstractResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

class StreamTrackingTest {
    private static final int PREFIX = 16384;
    private static final String PATH = "/api/diet/photos/1";

    @FunctionalInterface
    interface StreamEnd {
        int read() throws IOException;
    }

    @RestController
    static class ImageEndpoint {
        private final StreamEnd end;
        private final int length;

        ImageEndpoint(StreamEnd end, int length) {
            this.end = end;
            this.length = length;
        }

        @GetMapping(value = "/api/diet/photos/{id}", produces = MediaType.IMAGE_PNG_VALUE)
        public Resource photo() {
            return new AbstractResource() {
                @Override public String getDescription() { return "synthetic image"; }
                @Override public long contentLength() { return length; }

                @Override public InputStream getInputStream() {
                    return new InputStream() {
                        private int remaining = PREFIX;

                        @Override public int read() throws IOException {
                            if (remaining == 0) return end.read();
                            remaining--;
                            return 1;
                        }
                    };
                }
            };
        }
    }

    @Test
    void committedImageReadFailureIsNotASuccess() throws Exception {
        checkStream(() -> { throw new IOException("synthetic read failure"); }, Trace.Outcome.SYSTEM);
    }

    @Test
    void wrappedReadFailureIsNotASuccess() throws Exception {
        checkStream(() -> { throw new UncheckedIOException(new IOException("synthetic read failure")); },
                Trace.Outcome.SYSTEM);
    }

    @Test
    void completedImageRemainsSuccessful() throws Exception {
        checkStream(() -> -1, Trace.Outcome.SUCCESS);
    }

    @Test
    void confirmedPeerDisconnectRemainsCancelled() throws Exception {
        checkStream(() -> { throw new ClientAbortException("synthetic disconnect"); }, Trace.Outcome.CANCELLED);
    }

    @Test
    void unusableResponseWithoutPeerEvidenceRemainsInterrupted() throws Exception {
        checkStream(() -> { throw new AsyncRequestNotUsableException("synthetic interruption"); },
                Trace.Outcome.INTERRUPTED);
    }

    private void checkStream(StreamEnd end, Trace.Outcome expected) throws Exception {
        DiagnosticStore store = mock(DiagnosticStore.class);
        int length = expected == Trace.Outcome.SUCCESS ? PREFIX : PREFIX + 1;
        var mvc = MockMvcBuilders.standaloneSetup(new ImageEndpoint(end, length))
                .setControllerAdvice(new RequestTracking.ResultAdvice(), new GlobalExceptionHandler())
                .addFilters(new RequestTracking().traceFilter(store).getFilter()).build();
        var response = mvc.perform(get(PATH).servletPath(PATH)).andReturn().getResponse();
        assertTrue(response.isCommitted());
        assertEquals(200, response.getStatus());
        byte[] prefix = new byte[PREFIX];
        Arrays.fill(prefix, (byte) 1);
        assertArrayEquals(prefix, response.getContentAsByteArray());
        assertNull(response.getHeader("X-Error-Id"));
        var trace = ArgumentCaptor.forClass(Trace.class);
        verify(store, times(1)).finish(trace.capture(), eq(200));
        assertTrue(trace.getValue().binary);
        assertEquals(expected, trace.getValue().outcome(200));
    }
}
