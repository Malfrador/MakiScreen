package de.erethon.mccinema.video.film;

import java.util.Arrays;

/** Four-color 16x16 region mode in the otherwise unused carrier bit 1784. */
final class FilmRegionPalette {
    private static final int FLAG_BIT = 1784;

    private FilmRegionPalette() {}

    /** Four RGB colors followed by sixteen two-bit block indices. */
    static int[] find(int[] pixels, int stride, int originX, int originY,
                      int macroX, int macroY) {
        int[] palette = new int[20];
        int count = 0;
        int x0 = originX + macroX * 16, y0 = originY + macroY * 16;
        for (int by = 0; by < 4; by++) {
            for (int bx = 0; bx < 4; bx++) {
                int x = x0 + bx * 4, y = y0 + by * 4;
                int color = pixels[y * stride + x] & 0xffffff;
                for (int row = 0; row < 4; row++) {
                    int offset = (y + row) * stride + x;
                    for (int col = 0; col < 4; col++) {
                        if ((pixels[offset + col] & 0xffffff) != color) return null;
                    }
                }
                int index = 0;
                while (index < count && palette[index] != color) index++;
                if (index == count) {
                    if (count == 4) return null;
                    palette[count++] = color;
                }
                palette[4 + by * 4 + bx] = index;
            }
        }
        return palette;
    }

    static boolean isPalette(byte[] data, int macroX, int macroY) {
        return data != null && getRaw(data, macroX, macroY, FLAG_BIT, 1) != 0;
    }

    static void clear(byte[] data, int macroX, int macroY) {
        for (int row = 0; row < 16; row++) {
            int start = (macroY * 16 + row) * 128 + macroX * 16;
            Arrays.fill(data, start, start + (row == 15 ? 15 : 16), (byte) 4);
        }
    }

    static void clearFlag(byte[] data, int macroX, int macroY) {
        putRaw(data, macroX, macroY, FLAG_BIT, 1, 0);
    }

    static void write(byte[] data, int macroX, int macroY, int[] palette) {
        clear(data, macroX, macroY);
        for (int i = 0; i < 4; i++) {
            int color = palette[i];
            putRaw(data, macroX, macroY, i * 24, 8, color >>> 16 & 255);
            putRaw(data, macroX, macroY, i * 24 + 8, 8, color >>> 8 & 255);
            putRaw(data, macroX, macroY, i * 24 + 16, 8, color & 255);
        }
        for (int i = 0; i < 16; i++) {
            putRaw(data, macroX, macroY, 96 + i * 2, 2, palette[4 + i]);
        }
        putRaw(data, macroX, macroY, FLAG_BIT, 1, 1);
    }

    static int color(byte[] data, int macroX, int macroY, int block) {
        int index = getRaw(data, macroX, macroY, 96 + block * 2, 2);
        int base = index * 24;
        return getRaw(data, macroX, macroY, base, 8) << 16
            | getRaw(data, macroX, macroY, base + 8, 8) << 8
            | getRaw(data, macroX, macroY, base + 16, 8);
    }

    static int changedSymbols(byte[] current, byte[] previous, int macroX, int macroY) {
        if (previous == null) return 255;
        int changed = 0;
        for (int symbol = 0; symbol < 255; symbol++) {
            int index = symbolIndex(macroX, macroY, symbol);
            if (current[index] != previous[index]) changed++;
        }
        return changed;
    }

    private static void putRaw(byte[] data, int macroX, int macroY, int bit, int count, int value) {
        int symbol = bit / 7, shift = bit % 7;
        int first = getSymbol(data, macroX, macroY, symbol);
        int mask = ((1 << count) - 1) << shift;
        int packed = first;
        if (shift + count > 7) packed |= getSymbol(data, macroX, macroY, symbol + 1) << 7;
        packed = (packed & ~mask) | ((value << shift) & mask);
        setSymbol(data, macroX, macroY, symbol, packed & 127);
        if (shift + count > 7) setSymbol(data, macroX, macroY, symbol + 1, packed >>> 7 & 127);
    }

    private static int getRaw(byte[] data, int macroX, int macroY, int bit, int count) {
        int symbol = bit / 7, shift = bit % 7;
        int packed = getSymbol(data, macroX, macroY, symbol);
        if (shift + count > 7) packed |= getSymbol(data, macroX, macroY, symbol + 1) << 7;
        return packed >>> shift & ((1 << count) - 1);
    }

    private static int getSymbol(byte[] data, int macroX, int macroY, int symbol) {
        return (data[symbolIndex(macroX, macroY, symbol)] & 255) - 4;
    }

    private static void setSymbol(byte[] data, int macroX, int macroY, int symbol, int value) {
        data[symbolIndex(macroX, macroY, symbol)] = (byte) (value + 4);
    }

    private static int symbolIndex(int macroX, int macroY, int symbol) {
        return (macroY * 16 + symbol / 16) * 128 + macroX * 16 + symbol % 16;
    }
}
