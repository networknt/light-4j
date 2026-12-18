package com.networknt.utility;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StreamUtilsTest {
    @Test
    void copyRangeLeavesNextByteUnread() throws IOException {
        byte[] data = new byte[StreamUtils.BUFFER_SIZE + 2];
        data[data.length - 1] = 42;
        ByteArrayInputStream in = new ByteArrayInputStream(data);
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        assertEquals(data.length - 1, StreamUtils.copyRange(in, out, 0, data.length - 2));
        assertEquals(data.length - 1, out.size());
        assertEquals(42, in.read());
    }
}
