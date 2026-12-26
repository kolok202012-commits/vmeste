package ru.vmeste.app;

/** Сжатие голоса IMA ADPCM, 4:1. Каждый блок самостоятелен. */
public final class Adpcm {
    private static final int[] INDEX = {-1, -1, -1, -1, 2, 4, 6, 8};
    private static final int[] STEP = {7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37,
            41, 45, 50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279,
            307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552,
            1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132,
            7845, 8630, 9493, 10442, 11487, 12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086,
            29794, 32767};

    /** state = {предыдущее значение, индекс шага}, меняется по ходу. Число отсчётов чётное. */
    public static byte[] encode(short[] pcm, int[] state) {
        byte[] out = new byte[3 + pcm.length / 2];
        out[0] = (byte) (state[0] >> 8);
        out[1] = (byte) state[0];
        out[2] = (byte) state[1];
        for (int i = 0; i < pcm.length / 2 * 2; i++) {
            int step = STEP[state[1]], diff = pcm[i] - state[0], code = 0;
            if (diff < 0) { code = 8; diff = -diff; }
            if (diff >= step) { code |= 4; diff -= step; }
            if (diff >= step >> 1) { code |= 2; diff -= step >> 1; }
            if (diff >= step >> 2) code |= 1;
            apply(code, state);
            out[3 + i / 2] |= (byte) (i % 2 == 0 ? code : code << 4);
        }
        return out;
    }

    public static short[] decode(byte[] data) {
        int[] state = {(short) (((data[0] & 0xff) << 8) | (data[1] & 0xff)), Math.min(data[2] & 0xff, 88)};
        short[] out = new short[(data.length - 3) * 2];
        for (int i = 0; i < out.length; i++) {
            int b = data[3 + i / 2] & 0xff;
            apply(i % 2 == 0 ? b & 15 : b >> 4, state);
            out[i] = (short) state[0];
        }
        return out;
    }

    private static void apply(int code, int[] state) {
        int step = STEP[state[1]], d = step >> 3;
        if ((code & 4) != 0) d += step;
        if ((code & 2) != 0) d += step >> 1;
        if ((code & 1) != 0) d += step >> 2;
        state[0] = Math.max(-32768, Math.min(32767, state[0] + ((code & 8) != 0 ? -d : d)));
        state[1] = Math.max(0, Math.min(88, state[1] + INDEX[code & 7]));
    }
}
