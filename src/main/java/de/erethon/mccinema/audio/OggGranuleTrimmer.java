package de.erethon.mccinema.audio;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Trims Vorbis encoder padding using the final Ogg page's sample position.
 *  We need perfect 10s chunks without any silence padding, otherwise the video and audio will drift out of sync. */
 * */
final class OggGranuleTrimmer {
    private OggGranuleTrimmer() {}

    static void trim(Path file, long samples) throws IOException {
        byte[] data = Files.readAllBytes(file);
        int page = 0;
        int lastPage = -1;
        int lastLength = 0;
        while (page < data.length) {
            if (page + 27 > data.length || data[page] != 'O' || data[page + 1] != 'g'
                || data[page + 2] != 'g' || data[page + 3] != 'S' || data[page + 4] != 0) {
                throw new IOException("Invalid Ogg page in " + file);
            }
            int segments = data[page + 26] & 0xff;
            if (page + 27 + segments > data.length) throw new IOException("Truncated Ogg page in " + file);
            int length = 27 + segments;
            for (int i = 0; i < segments; i++) length += data[page + 27 + i] & 0xff;
            if (page + length > data.length) throw new IOException("Truncated Ogg data in " + file);
            lastPage = page;
            lastLength = length;
            page += length;
        }
        if (lastPage < 0 || (data[lastPage + 5] & 4) == 0) {
            throw new IOException("Ogg end page missing in " + file);
        }
        long encodedSamples = readLong(data, lastPage + 6);
        if (encodedSamples == samples) return;
        if (encodedSamples < samples || encodedSamples - samples >= 1024) {
            throw new IOException("Unexpected Vorbis padding in " + file + ": " + encodedSamples + " vs " + samples);
        }
        writeLong(data, lastPage + 6, samples);
        for (int i = 22; i < 26; i++) data[lastPage + i] = 0;
        int crc = 0;
        for (int i = lastPage; i < lastPage + lastLength; i++) {
            crc ^= (data[i] & 0xff) << 24;
            for (int bit = 0; bit < 8; bit++) {
                crc = (crc << 1) ^ ((crc < 0) ? 0x04c11db7 : 0);
            }
        }
        for (int i = 0; i < 4; i++) data[lastPage + 22 + i] = (byte) (crc >>> (i * 8));
        Files.write(file, data);
    }

    private static long readLong(byte[] data, int offset) {
        long value = 0;
        for (int i = 7; i >= 0; i--) value = value << 8 | data[offset + i] & 0xffL;
        return value;
    }

    private static void writeLong(byte[] data, int offset, long value) {
        for (int i = 0; i < 8; i++) data[offset + i] = (byte) (value >>> (i * 8));
    }
}
