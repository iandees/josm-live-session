package org.openstreetmap.josm.plugins.livesession;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class QrCodeTest {
    private static String repeat(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append((char) ('a' + i % 26));
        }
        return sb.toString();
    }

    private static int versionOf(boolean[][] m) {
        return (m.length - 21) / 4 + 1;
    }

    private static void assertFinder(boolean[][] m, int row, int col) {
        for (int dy = 0; dy < 7; dy++) {
            for (int dx = 0; dx < 7; dx++) {
                int ring = Math.max(Math.max(dx, 6 - dx), Math.max(dy, 6 - dy));
                int d = Math.max(Math.abs(dx - 3), Math.abs(dy - 3));
                boolean expected = d != 2;
                assertEquals(expected, m[row + dy][col + dx], "finder module " + dy + "," + dx + " ring " + ring);
            }
        }
    }

    @Test
    void matrixIsSquareWithTheRightSize() {
        boolean[][] m = QrCode.encode("hello");
        assertEquals(21, m.length);
        for (boolean[] row : m) {
            assertEquals(21, row.length);
        }
    }

    @Test
    void hasThreeFinderPatterns() {
        for (String text : new String[] {"hello", repeat(100), repeat(213)}) {
            boolean[][] m = QrCode.encode(text);
            int n = m.length;
            assertFinder(m, 0, 0);
            assertFinder(m, 0, n - 7);
            assertFinder(m, n - 7, 0);
        }
    }

    @Test
    void picksTheSmallestVersionAtCapacityBoundaries() {
        int[] capacity = {14, 26, 42, 62, 84, 106, 122, 152, 180, 213};
        for (int i = 0; i < capacity.length; i++) {
            int version = i + 1;
            boolean[][] atCapacity = QrCode.encode(repeat(capacity[i]));
            assertEquals(version, versionOf(atCapacity), "capacity of v" + version);
            assertEquals(21 + 4 * (version - 1), atCapacity.length);
            if (version < capacity.length) {
                boolean[][] over = QrCode.encode(repeat(capacity[i] + 1));
                assertEquals(version + 1, versionOf(over), "one over capacity of v" + version);
            }
        }
    }

    @Test
    void emptyTextUsesVersionOne() {
        assertEquals(21, QrCode.encode("").length);
    }

    @Test
    void tooLongTextIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> QrCode.encode(repeat(214)));
    }

    @Test
    void capacityIsMeasuredInUtf8Bytes() {
        // 7 characters of 2 bytes each = 14 bytes fits version 1, 8 characters need version 2
        assertEquals(21, QrCode.encode("\u00e9\u00e9\u00e9\u00e9\u00e9\u00e9\u00e9").length);
        assertEquals(25, QrCode.encode("\u00e9\u00e9\u00e9\u00e9\u00e9\u00e9\u00e9\u00e9").length);
        assertTrue(QrCode.encode("Z\u00fcrich \u2013 \u6771\u4eac").length >= 21);
    }

    @Test
    void encodingIsDeterministic() {
        String text = "https://live.mapki.com/s/abcdef0123456789#p=k3yx9z8q";
        boolean[][] a = QrCode.encode(text);
        boolean[][] b = QrCode.encode(text);
        assertEquals(a.length, b.length);
        for (int i = 0; i < a.length; i++) {
            assertArrayEquals(a[i], b[i]);
        }
    }
}
