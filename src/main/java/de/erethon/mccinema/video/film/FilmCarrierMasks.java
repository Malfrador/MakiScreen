package de.erethon.mccinema.video.film;

/** Precomputed carrier masks for fields unused by a motion record. */
final class FilmCarrierMasks {
    private static final int[][] SYMBOLS = new int[16][];
    private static final int[][] MASKS = new int[16][];

    static {
        for (int record = 0; record < 16; record++) {
            int[] masks = new int[255];
            for (int field = 24; field < FilmCodec.RECORD_BITS; field++) {
                int bit = field < 32 ? 259 + record * 28 + field - 16
                    : field < 96 ? 707 + record * 64 + field - 32
                    : field < 108 ? 259 + record * 28 + field - 80
                    : 1736 + record * 3;
                masks[bit / 7] |= 1 << (bit % 7);
            }
            int count = 0;
            for (int mask : masks) if (mask != 0) count++;
            SYMBOLS[record] = new int[count];
            MASKS[record] = new int[count];
            int index = 0;
            for (int symbol = 0; symbol < masks.length; symbol++) {
                if (masks[symbol] == 0) continue;
                SYMBOLS[record][index] = symbol;
                MASKS[record][index] = masks[symbol];
                index++;
            }
        }
    }

    private FilmCarrierMasks() {}

    static void clearMotionPadding(byte[] data, int macroX, int macroY, int record) {
        int[] symbols = SYMBOLS[record], masks = MASKS[record];
        for (int i = 0; i < symbols.length; i++) {
            int symbol = symbols[i];
            int index = (macroY * 16 + symbol / 16) * FilmCodec.TILE_SIZE
                + macroX * 16 + symbol % 16;
            int value = ((data[index] & 255) - 4) & ~masks[i];
            data[index] = (byte) (value + 4);
        }
    }
}
