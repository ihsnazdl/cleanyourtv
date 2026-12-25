package com.gathin.tvhome;

import android.graphics.Bitmap;
import android.graphics.Color;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Lightweight zero-dependency ISO/IEC 18004 QR Code encoder (Byte mode, EC Level L, Versions 1-8).
 * Generates crisp scannable Bitmaps offline for the TV Web Remote URL and Guest Wi-Fi credentials.
 */
final class QrCode {
    private static final int[] TOTAL_CODEWORDS = {0, 26, 44, 70, 100, 134, 172, 196, 242};
    private static final int[] EC_PER_BLOCK_L  = {0,  7, 10, 15,  20,  26,  18,  20,  24};
    private static final int[] NUM_BLOCKS_L    = {0,  1,  1,  1,   1,   1,   2,   2,   2};
    private static final int[][] ALIGN_POS = {
            {}, {}, {6, 18}, {6, 22}, {6, 26}, {6, 30}, {6, 34}, {6, 22, 38}, {6, 24, 42}
    };

    private QrCode() {}

    static Bitmap renderBitmap(String text, int sizePx) {
        if (text == null || text.isEmpty()) return null;
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        int ver = chooseVersion(data.length);
        if (ver < 0) return null;

        boolean[][] modules = encode(data, ver);
        int n = modules.length;
        int quiet = 3;
        int total = n + quiet * 2;
        int scale = Math.max(2, sizePx / total);
        int outSize = total * scale;

        int[] pixels = new int[outSize * outSize];
        Arrays.fill(pixels, Color.WHITE);
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                if (!modules[y][x]) continue;
                int px0 = (x + quiet) * scale;
                int py0 = (y + quiet) * scale;
                for (int dy = 0; dy < scale; dy++) {
                    int rowOff = (py0 + dy) * outSize + px0;
                    for (int dx = 0; dx < scale; dx++) {
                        pixels[rowOff + dx] = 0xFF0A0D14;
                    }
                }
            }
        }
        Bitmap bmp = Bitmap.createBitmap(outSize, outSize, Bitmap.Config.ARGB_8888);
        bmp.setPixels(pixels, 0, outSize, 0, 0, outSize, outSize);
        return bmp;
    }

    private static int chooseVersion(int byteLen) {
        for (int v = 1; v <= 8; v++) {
            int dataCap = TOTAL_CODEWORDS[v] - EC_PER_BLOCK_L[v] * NUM_BLOCKS_L[v];
            // 4-bit mode + 8-bit length + byteLen*8 + 4-bit terminator
            int neededBytes = (4 + 8 + byteLen * 8 + 7) / 8;
            if (neededBytes <= dataCap) return v;
        }
        return -1;
    }

    private static boolean[][] encode(byte[] data, int ver) {
        int totalCw = TOTAL_CODEWORDS[ver];
        int ecPerBlock = EC_PER_BLOCK_L[ver];
        int blocks = NUM_BLOCKS_L[ver];
        int dataCw = totalCw - ecPerBlock * blocks;

        // 1. Build bit stream: Byte mode (0100), 8-bit length, payload, terminator, pad bytes
        byte[] dc = new byte[dataCw];
        int bitPos = 0;
        bitPos = appendBits(dc, bitPos, 0b0100, 4);
        bitPos = appendBits(dc, bitPos, data.length, 8);
        for (byte b : data) bitPos = appendBits(dc, bitPos, b & 0xFF, 8);
        int rem = dataCw * 8 - bitPos;
        if (rem > 0) bitPos = appendBits(dc, bitPos, 0, Math.min(4, rem));
        if ((bitPos & 7) != 0) bitPos = (bitPos + 7) & ~7;
        int byteIdx = bitPos / 8;
        int padToggle = 0;
        while (byteIdx < dataCw) {
            dc[byteIdx++] = (byte) (padToggle == 0 ? 0xEC : 0x11);
            padToggle ^= 1;
        }

        // 2. Split into blocks & compute Reed-Solomon EC codewords
        int shortBlockLen = dataCw / blocks;
        int numLong = dataCw % blocks;
        byte[][] dataBlocks = new byte[blocks][];
        byte[][] ecBlocks = new byte[blocks][];
        int offset = 0;
        for (int b = 0; b < blocks; b++) {
            int len = shortBlockLen + (b >= blocks - numLong ? 1 : 0);
            dataBlocks[b] = Arrays.copyOfRange(dc, offset, offset + len);
            offset += len;
            ecBlocks[b] = rsRemainder(dataBlocks[b], ecPerBlock);
        }

        // 3. Interleave data & EC codewords
        byte[] finalCw = new byte[totalCw];
        int k = 0;
        int maxDataLen = shortBlockLen + (numLong > 0 ? 1 : 0);
        for (int i = 0; i < maxDataLen; i++) {
            for (int b = 0; b < blocks; b++) {
                if (i < dataBlocks[b].length) finalCw[k++] = dataBlocks[b][i];
            }
        }
        for (int i = 0; i < ecPerBlock; i++) {
            for (int b = 0; b < blocks; b++) {
                finalCw[k++] = ecBlocks[b][i];
            }
        }

        // 4. Construct module matrix
        int size = ver * 4 + 17;
        boolean[][] m = new boolean[size][size];
        boolean[][] fn = new boolean[size][size];

        drawFinder(m, fn, 0, 0);
        drawFinder(m, fn, size - 7, 0);
        drawFinder(m, fn, 0, size - 7);

        // Timing patterns
        for (int i = 8; i < size - 8; i++) {
            setFn(m, fn, i, 6, (i & 1) == 0);
            setFn(m, fn, 6, i, (i & 1) == 0);
        }

        // Alignment patterns
        int[] ap = ALIGN_POS[ver];
        for (int r : ap) {
            for (int c : ap) {
                if (fn[r][c]) continue;
                drawAlignment(m, fn, c, r);
            }
        }

        // Dark module & reserve format info areas
        setFn(m, fn, 8, size - 8, true);
        for (int i = 0; i <= 8; i++) {
            if (!fn[8][i]) fn[8][i] = true;
            if (!fn[i][8]) fn[i][8] = true;
        }
        for (int i = size - 8; i < size; i++) {
            fn[8][i] = true;
            fn[i][8] = true;
        }
        // Version info (ver >= 7)
        if (ver >= 7) {
            int vBits = versionInfoBits(ver);
            for (int i = 0; i < 18; i++) {
                boolean bit = ((vBits >>> i) & 1) != 0;
                int a = size - 11 + (i % 3);
                int b = i / 3;
                setFn(m, fn, a, b, bit);
                setFn(m, fn, b, a, bit);
            }
        }

        // 5. Place data bits in upward/downward zig-zag columns
        int bitIdx = 0;
        int totalBits = finalCw.length * 8;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            boolean upward = ((right + 1) & 2) == 0;
            for (int step = 0; step < size; step++) {
                int y = upward ? (size - 1 - step) : step;
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    if (!fn[y][x]) {
                        boolean dark = false;
                        if (bitIdx < totalBits) {
                            dark = ((finalCw[bitIdx >>> 3] >>> (7 - (bitIdx & 7))) & 1) != 0;
                            bitIdx++;
                        }
                        m[y][x] = dark;
                    }
                }
            }
        }

        // 6. Pick best mask (0..7) by simple penalty score & apply format info (EC Level L = 01)
        int bestMask = 0;
        int bestPen = Integer.MAX_VALUE;
        boolean[][] bestMat = null;
        for (int mask = 0; mask < 8; mask++) {
            boolean[][] cand = copy(m);
            applyMask(cand, fn, mask);
            drawFormat(cand, 0b01, mask); // EC Level L = 01
            int pen = penalty(cand);
            if (pen < bestPen) {
                bestPen = pen;
                bestMask = mask;
                bestMat = cand;
            }
        }
        return bestMat != null ? bestMat : m;
    }

    private static int appendBits(byte[] buf, int bitPos, int val, int count) {
        for (int i = count - 1; i >= 0; i--) {
            if (((val >>> i) & 1) != 0) {
                buf[bitPos >>> 3] |= (byte) (1 << (7 - (bitPos & 7)));
            }
            bitPos++;
        }
        return bitPos;
    }

    private static void setFn(boolean[][] m, boolean[][] fn, int x, int y, boolean dark) {
        if (x < 0 || y < 0 || y >= m.length || x >= m.length) return;
        m[y][x] = dark;
        fn[y][x] = true;
    }

    private static void drawFinder(boolean[][] m, boolean[][] fn, int x0, int y0) {
        for (int dy = -1; dy <= 7; dy++) {
            for (int dx = -1; dx <= 7; dx++) {
                int x = x0 + dx, y = y0 + dy;
                if (x < 0 || y < 0 || x >= m.length || y >= m.length) continue;
                int dist = Math.max(Math.abs(dx - 3), Math.abs(dy - 3));
                boolean dark = dist != 2 && dist != 4;
                setFn(m, fn, x, y, dark);
            }
        }
    }

    private static void drawAlignment(boolean[][] m, boolean[][] fn, int cx, int cy) {
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                int dist = Math.max(Math.abs(dx), Math.abs(dy));
                setFn(m, fn, cx + dx, cy + dy, dist != 1);
            }
        }
    }

    private static void applyMask(boolean[][] m, boolean[][] fn, int mask) {
        int n = m.length;
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                if (fn[y][x]) continue;
                boolean invert;
                switch (mask) {
                    case 0: invert = (x + y) % 2 == 0; break;
                    case 1: invert = y % 2 == 0; break;
                    case 2: invert = x % 3 == 0; break;
                    case 3: invert = (x + y) % 3 == 0; break;
                    case 4: invert = (x / 3 + y / 2) % 2 == 0; break;
                    case 5: invert = (x * y) % 2 + (x * y) % 3 == 0; break;
                    case 6: invert = ((x * y) % 2 + (x * y) % 3) % 2 == 0; break;
                    default: invert = ((x + y) % 2 + (x * y) % 3) % 2 == 0; break;
                }
                if (invert) m[y][x] = !m[y][x];
            }
        }
    }

    private static void drawFormat(boolean[][] m, int eclBits, int mask) {
        int data = (eclBits << 3) | mask;
        int rem = data;
        for (int i = 0; i < 10; i++) rem = (rem << 1) ^ (((rem >>> 9) & 1) * 0x537);
        int bits = ((data << 10) | rem) ^ 0x5412;
        int n = m.length;
        for (int i = 0; i <= 5; i++) m[i][8] = ((bits >>> i) & 1) != 0;
        m[7][8] = ((bits >>> 6) & 1) != 0;
        m[8][8] = ((bits >>> 7) & 1) != 0;
        m[8][7] = ((bits >>> 8) & 1) != 0;
        for (int i = 9; i < 15; i++) m[8][14 - i] = ((bits >>> i) & 1) != 0;

        for (int i = 0; i < 8; i++) m[8][n - 1 - i] = ((bits >>> i) & 1) != 0;
        for (int i = 8; i < 15; i++) m[n - 15 + i][8] = ((bits >>> i) & 1) != 0;
        m[n - 8][8] = true;
    }

    private static int versionInfoBits(int ver) {
        int rem = ver;
        for (int i = 0; i < 12; i++) rem = (rem << 1) ^ (((rem >>> 11) & 1) * 0x1F25);
        return (ver << 12) | rem;
    }

    private static int penalty(boolean[][] m) {
        int n = m.length;
        int score = 0;
        for (int y = 0; y < n; y++) {
            int run = 1;
            for (int x = 1; x < n; x++) {
                if (m[y][x] == m[y][x - 1]) {
                    run++;
                    if (run == 5) score += 3;
                    else if (run > 5) score++;
                } else run = 1;
            }
        }
        for (int x = 0; x < n; x++) {
            int run = 1;
            for (int y = 1; y < n; y++) {
                if (m[y][x] == m[y - 1][x]) {
                    run++;
                    if (run == 5) score += 3;
                    else if (run > 5) score++;
                } else run = 1;
            }
        }
        for (int y = 0; y < n - 1; y++) {
            for (int x = 0; x < n - 1; x++) {
                boolean c = m[y][x];
                if (c == m[y][x + 1] && c == m[y + 1][x] && c == m[y + 1][x + 1]) score += 3;
            }
        }
        return score;
    }

    private static boolean[][] copy(boolean[][] src) {
        boolean[][] out = new boolean[src.length][];
        for (int i = 0; i < src.length; i++) out[i] = Arrays.copyOf(src[i], src[i].length);
        return out;
    }

    // Reed-Solomon over GF(256), primitive poly 0x11D
    private static byte[] rsRemainder(byte[] data, int degree) {
        int[] gen = rsGenerator(degree);
        int[] rem = new int[degree];
        for (byte b : data) {
            int factor = (b & 0xFF) ^ rem[0];
            System.arraycopy(rem, 1, rem, 0, degree - 1);
            rem[degree - 1] = 0;
            for (int i = 0; i < degree; i++) {
                rem[i] ^= gfMul(gen[i], factor);
            }
        }
        byte[] out = new byte[degree];
        for (int i = 0; i < degree; i++) out[i] = (byte) rem[i];
        return out;
    }

    private static int[] rsGenerator(int degree) {
        int[] poly = new int[degree];
        poly[degree - 1] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++) {
            for (int j = 0; j < degree; j++) {
                poly[j] = gfMul(poly[j], root);
                if (j + 1 < degree) poly[j] ^= poly[j + 1];
            }
            root = gfMul(root, 2);
        }
        return poly;
    }

    private static int gfMul(int x, int y) {
        int z = 0;
        for (int i = 7; i >= 0; i--) {
            z = (z << 1) ^ ((z >>> 7) * 0x11D);
            z ^= ((y >>> i) & 1) * x;
        }
        return z;
    }
}
