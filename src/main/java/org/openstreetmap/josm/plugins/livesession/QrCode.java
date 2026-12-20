package org.openstreetmap.josm.plugins.livesession;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * A small, dependency-free QR code encoder. It supports byte mode (UTF-8), error correction level M
 * and versions 1 to 10, which is enough for session links shown in a dialog.
 */
public final class QrCode {

    private static final int MIN_VERSION = 1;
    private static final int MAX_VERSION = 10;

    /** Error correction codewords per block, level M, index = version. */
    private static final int[] EC_PER_BLOCK = {0, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26};
    /** Number of blocks in group 1, level M, index = version. */
    private static final int[] BLOCKS_G1 = {0, 1, 1, 1, 2, 2, 4, 4, 2, 3, 4};
    /** Data codewords per block in group 1, level M, index = version. */
    private static final int[] DATA_G1 = {0, 16, 28, 44, 32, 43, 27, 31, 38, 36, 43};
    /** Number of blocks in group 2 (each with one more data codeword), level M, index = version. */
    private static final int[] BLOCKS_G2 = {0, 0, 0, 0, 0, 0, 0, 0, 2, 2, 1};

    private static final int[][] ALIGNMENT = {
        {}, {}, {6, 18}, {6, 22}, {6, 26}, {6, 30}, {6, 34},
        {6, 22, 38}, {6, 24, 42}, {6, 26, 46}, {6, 28, 50}
    };

    private final int version;
    private final int size;
    private final boolean[][] modules;
    private final boolean[][] isFunction;

    private QrCode(int version, byte[] dataCodewords) {
        this.version = version;
        this.size = 17 + 4 * version;
        this.modules = new boolean[size][size];
        this.isFunction = new boolean[size][size];
        drawFunctionPatterns();
        drawCodewords(addEccAndInterleave(dataCodewords));
        int bestMask = 0;
        int bestPenalty = Integer.MAX_VALUE;
        for (int mask = 0; mask < 8; mask++) {
            applyMask(mask);
            drawFormatBits(mask);
            int penalty = penaltyScore();
            if (penalty < bestPenalty) {
                bestPenalty = penalty;
                bestMask = mask;
            }
            applyMask(mask); // undo
        }
        applyMask(bestMask);
        drawFormatBits(bestMask);
    }

    /**
     * Encodes text as a QR code (byte mode, UTF-8, error correction level M, smallest version 1 to 10 that fits).
     *
     * @param text the text to encode
     * @return the module matrix indexed [row][column], true for dark modules, without the quiet zone
     * @throws IllegalArgumentException if the text does not fit into a version 10 symbol
     */
    public static boolean[][] encode(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        int version = -1;
        for (int v = MIN_VERSION; v <= MAX_VERSION; v++) {
            if (bytes.length <= byteCapacity(v)) {
                version = v;
                break;
            }
        }
        if (version < 0) {
            throw new IllegalArgumentException("Text is too long for a QR code: " + bytes.length
                + " bytes, at most " + byteCapacity(MAX_VERSION) + " are supported");
        }
        int countBits = version < 10 ? 8 : 16;
        List<Boolean> bits = new ArrayList<>();
        appendBits(bits, 0x4, 4);
        appendBits(bits, bytes.length, countBits);
        for (byte b : bytes) {
            appendBits(bits, b & 0xFF, 8);
        }
        int capacityBits = dataCodewords(version) * 8;
        appendBits(bits, 0, Math.min(4, capacityBits - bits.size()));
        appendBits(bits, 0, (8 - bits.size() % 8) % 8);
        for (int pad = 0xEC; bits.size() < capacityBits; pad ^= 0xEC ^ 0x11) {
            appendBits(bits, pad, 8);
        }
        byte[] data = new byte[bits.size() / 8];
        for (int i = 0; i < bits.size(); i++) {
            if (bits.get(i)) {
                data[i >>> 3] |= 1 << (7 - (i & 7));
            }
        }
        QrCode qr = new QrCode(version, data);
        boolean[][] result = new boolean[qr.size][];
        for (int y = 0; y < qr.size; y++) {
            result[y] = qr.modules[y].clone();
        }
        return result;
    }

    private static int dataCodewords(int version) {
        return BLOCKS_G1[version] * DATA_G1[version] + BLOCKS_G2[version] * (DATA_G1[version] + 1);
    }

    private static int byteCapacity(int version) {
        int overheadBits = 4 + (version < 10 ? 8 : 16);
        return (dataCodewords(version) * 8 - overheadBits) / 8;
    }

    private static void appendBits(List<Boolean> bits, int value, int count) {
        for (int i = count - 1; i >= 0; i--) {
            bits.add(((value >>> i) & 1) != 0);
        }
    }

    // ---- Reed-Solomon ----

    private static int gfMultiply(int x, int y) {
        int z = 0;
        for (int i = 7; i >= 0; i--) {
            z = (z << 1) ^ ((z >>> 7) * 0x11D);
            z ^= ((y >>> i) & 1) * x;
        }
        return z;
    }

    private static int[] generatorPolynomial(int degree) {
        int[] result = new int[degree];
        result[degree - 1] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++) {
            for (int j = 0; j < degree; j++) {
                result[j] = gfMultiply(result[j], root);
                if (j + 1 < degree) {
                    result[j] ^= result[j + 1];
                }
            }
            root = gfMultiply(root, 0x02);
        }
        return result;
    }

    private static int[] remainder(int[] data, int[] divisor) {
        int[] result = new int[divisor.length];
        for (int b : data) {
            int factor = b ^ result[0];
            System.arraycopy(result, 1, result, 0, result.length - 1);
            result[result.length - 1] = 0;
            for (int i = 0; i < result.length; i++) {
                result[i] ^= gfMultiply(divisor[i], factor);
            }
        }
        return result;
    }

    private byte[] addEccAndInterleave(byte[] data) {
        int eccLen = EC_PER_BLOCK[version];
        int numBlocks = BLOCKS_G1[version] + BLOCKS_G2[version];
        int[] divisor = generatorPolynomial(eccLen);
        int[][] blockData = new int[numBlocks][];
        int[][] blockEcc = new int[numBlocks][];
        int pos = 0;
        int maxData = 0;
        for (int i = 0; i < numBlocks; i++) {
            int len = DATA_G1[version] + (i < BLOCKS_G1[version] ? 0 : 1);
            blockData[i] = new int[len];
            for (int j = 0; j < len; j++) {
                blockData[i][j] = data[pos++] & 0xFF;
            }
            blockEcc[i] = remainder(blockData[i], divisor);
            maxData = Math.max(maxData, len);
        }
        byte[] out = new byte[numBlocks * eccLen + dataCodewords(version)];
        int o = 0;
        for (int j = 0; j < maxData; j++) {
            for (int i = 0; i < numBlocks; i++) {
                if (j < blockData[i].length) {
                    out[o++] = (byte) blockData[i][j];
                }
            }
        }
        for (int j = 0; j < eccLen; j++) {
            for (int i = 0; i < numBlocks; i++) {
                out[o++] = (byte) blockEcc[i][j];
            }
        }
        return out;
    }

    // ---- Function patterns ----

    private void setFunction(int x, int y, boolean dark) {
        modules[y][x] = dark;
        isFunction[y][x] = true;
    }

    private void drawFunctionPatterns() {
        for (int i = 0; i < size; i++) {
            setFunction(6, i, i % 2 == 0);
            setFunction(i, 6, i % 2 == 0);
        }
        drawFinder(3, 3);
        drawFinder(size - 4, 3);
        drawFinder(3, size - 4);
        int[] pos = ALIGNMENT[version];
        for (int i = 0; i < pos.length; i++) {
            for (int j = 0; j < pos.length; j++) {
                boolean finderCorner = (i == 0 && j == 0) || (i == 0 && j == pos.length - 1)
                    || (i == pos.length - 1 && j == 0);
                if (!finderCorner) {
                    drawAlignment(pos[i], pos[j]);
                }
            }
        }
        drawFormatBits(0); // reserve the area
        drawVersion();
    }

    private void drawFinder(int cx, int cy) {
        for (int dy = -4; dy <= 4; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                int dist = Math.max(Math.abs(dx), Math.abs(dy));
                int x = cx + dx;
                int y = cy + dy;
                if (x >= 0 && x < size && y >= 0 && y < size) {
                    setFunction(x, y, dist != 2 && dist != 4);
                }
            }
        }
    }

    private void drawAlignment(int cx, int cy) {
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                setFunction(cx + dx, cy + dy, Math.max(Math.abs(dx), Math.abs(dy)) != 1);
            }
        }
    }

    private void drawFormatBits(int mask) {
        int data = mask; // error correction level M has indicator bits 00
        int rem = data;
        for (int i = 0; i < 10; i++) {
            rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
        }
        int bits = ((data << 10) | rem) ^ 0x5412;
        for (int i = 0; i <= 5; i++) {
            setFunction(8, i, bit(bits, i));
        }
        setFunction(8, 7, bit(bits, 6));
        setFunction(8, 8, bit(bits, 7));
        setFunction(7, 8, bit(bits, 8));
        for (int i = 9; i < 15; i++) {
            setFunction(14 - i, 8, bit(bits, i));
        }
        for (int i = 0; i < 8; i++) {
            setFunction(size - 1 - i, 8, bit(bits, i));
        }
        for (int i = 8; i < 15; i++) {
            setFunction(8, size - 15 + i, bit(bits, i));
        }
        setFunction(8, size - 8, true); // dark module
    }

    private void drawVersion() {
        if (version < 7) {
            return;
        }
        int rem = version;
        for (int i = 0; i < 12; i++) {
            rem = (rem << 1) ^ ((rem >>> 11) * 0x1F25);
        }
        int bits = (version << 12) | rem;
        for (int i = 0; i < 18; i++) {
            boolean dark = bit(bits, i);
            int a = size - 11 + i % 3;
            int b = i / 3;
            setFunction(a, b, dark);
            setFunction(b, a, dark);
        }
    }

    private static boolean bit(int value, int index) {
        return ((value >>> index) & 1) != 0;
    }

    // ---- Data placement, masking and scoring ----

    private void drawCodewords(byte[] data) {
        int i = 0;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) {
                right = 5;
            }
            for (int vert = 0; vert < size; vert++) {
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    boolean upward = ((right + 1) & 2) == 0;
                    int y = upward ? size - 1 - vert : vert;
                    if (!isFunction[y][x] && i < data.length * 8) {
                        modules[y][x] = bit(data[i >>> 3], 7 - (i & 7));
                        i++;
                    }
                }
            }
        }
    }

    private void applyMask(int mask) {
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                boolean invert;
                switch (mask) {
                    case 0: invert = (x + y) % 2 == 0; break;
                    case 1: invert = y % 2 == 0; break;
                    case 2: invert = x % 3 == 0; break;
                    case 3: invert = (x + y) % 3 == 0; break;
                    case 4: invert = (x / 3 + y / 2) % 2 == 0; break;
                    case 5: invert = x * y % 2 + x * y % 3 == 0; break;
                    case 6: invert = (x * y % 2 + x * y % 3) % 2 == 0; break;
                    default: invert = ((x + y) % 2 + x * y % 3) % 2 == 0; break;
                }
                if (invert && !isFunction[y][x]) {
                    modules[y][x] ^= true;
                }
            }
        }
    }

    private int penaltyScore() {
        int result = 0;
        // Rules 1 and 3 on rows then columns
        for (int pass = 0; pass < 2; pass++) {
            for (int a = 0; a < size; a++) {
                boolean[] line = new boolean[size];
                for (int b = 0; b < size; b++) {
                    line[b] = pass == 0 ? modules[a][b] : modules[b][a];
                }
                result += linePenalty(line);
            }
        }
        // Rule 2: 2x2 blocks of one colour
        for (int y = 0; y < size - 1; y++) {
            for (int x = 0; x < size - 1; x++) {
                boolean c = modules[y][x];
                if (c == modules[y][x + 1] && c == modules[y + 1][x] && c == modules[y + 1][x + 1]) {
                    result += 3;
                }
            }
        }
        // Rule 4: dark module proportion
        int dark = 0;
        for (boolean[] row : modules) {
            for (boolean m : row) {
                if (m) {
                    dark++;
                }
            }
        }
        int total = size * size;
        int k = (Math.abs(dark * 20 - total * 10) + total - 1) / total - 1;
        return result + Math.max(k, 0) * 10;
    }

    private static int linePenalty(boolean[] line) {
        int result = 0;
        int run = 1;
        for (int i = 1; i <= line.length; i++) {
            if (i < line.length && line[i] == line[i - 1]) {
                run++;
            } else {
                if (run >= 5) {
                    result += run - 2;
                }
                run = 1;
            }
        }
        boolean[] pattern = {true, false, true, true, true, false, true};
        for (int i = 0; i + 7 <= line.length; i++) {
            boolean match = true;
            for (int j = 0; j < 7 && match; j++) {
                match = line[i + j] == pattern[j];
            }
            if (match && (lightRun(line, i - 4, i) || lightRun(line, i + 7, i + 11))) {
                result += 40;
            }
        }
        return result;
    }

    /** True if all modules in [from, to) are light; positions outside the line count as light. */
    private static boolean lightRun(boolean[] line, int from, int to) {
        for (int i = Math.max(from, 0); i < Math.min(to, line.length); i++) {
            if (line[i]) {
                return false;
            }
        }
        return true;
    }
}
