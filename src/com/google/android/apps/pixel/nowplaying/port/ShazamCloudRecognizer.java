package com.google.android.apps.pixel.nowplaying.port;

import android.util.Base64;
import android.util.Log;

import com.google.android.apps.pixel.nowplaying.port.ProtoHelper.RecognizedTrack;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.TimeZone;
import java.util.UUID;
import java.util.zip.CRC32;

/**
 * Generates a Shazam-compatible acoustic fingerprint signature from 16 kHz mono 16-bit PCM
 * samples on-device and queries Shazam's discovery endpoint without requiring an API key.
 */
final class ShazamCloudRecognizer {
    private static final String TAG = "NowPlayingShazam";
    private static final int SAMPLE_RATE = 16000;
    private static final int SAMPLE_RATE_CODE = 3; // 16000 Hz
    private static final int FFT_SIZE = 2048;
    private static final int HOP_SIZE = 128;
    private static final int NUM_BINS = FFT_SIZE / 2 + 1; // 1025
    private static final int RING_SIZE = 256;
    private static final double MAX_TIME_SECONDS = 3.1;
    private static final int MAX_PEAKS = 255;
    private static final double SILENCE_RMS_THRESHOLD = 15.0;
    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 8000;

    private static final double[] HANNING_WINDOW = new double[FFT_SIZE];
    private static final int[] FORMER_SPREAD_OFFSETS = {-1, -3, -6};
    private static final int[] NEIGHBOR_OFFSETS = {-10, -7, -4, -3, 1, 2, 5, 8};
    private static final int[] OTHER_OFFSETS = {
            -53, -45, 165, 172, 179, 186, 193, 200, 214, 221, 228, 235, 242, 249
    };

    static {
        for (int i = 0; i < FFT_SIZE; i++) {
            HANNING_WINDOW[i] = 0.5 * (1.0 - Math.cos(2.0 * Math.PI * (i + 1) / (FFT_SIZE + 1)));
        }
    }

    private static final class SignatureResult {
        final String uri;
        final int sampleMs;

        SignatureResult(String uri, int sampleMs) {
            this.uri = uri;
            this.sampleMs = sampleMs;
        }
    }

    private static final class FrequencyPeak {
        final int fftPassNumber;
        final int peakMagnitude;
        final int correctedPeakFrequencyBin;

        FrequencyPeak(int fftPassNumber, int peakMagnitude, int correctedPeakFrequencyBin) {
            this.fftPassNumber = fftPassNumber;
            this.peakMagnitude = peakMagnitude;
            this.correctedPeakFrequencyBin = correctedPeakFrequencyBin;
        }
    }

    static RecognizedTrack recognize(short[] samples) {
        if (samples == null || samples.length < FFT_SIZE) return null;
        if (computeRms(samples) < SILENCE_RMS_THRESHOLD) {
            Log.d(TAG, "Audio clip is mostly silence; skipping Shazam lookup");
            return null;
        }
        SignatureResult sig = generateSignature(samples);
        if (sig == null) {
            Log.d(TAG, "Not enough spectral peaks to build Shazam signature");
            return null;
        }
        return queryShazam(sig);
    }

    private static double computeRms(short[] samples) {
        double sum = 0.0;
        for (short s : samples) {
            sum += (double) s * (double) s;
        }
        return Math.sqrt(sum / samples.length);
    }

    private static RecognizedTrack queryShazam(SignatureResult sig) {
        String uuid1 = UUID.randomUUID().toString().toUpperCase();
        String uuid2 = UUID.randomUUID().toString().toUpperCase();
        String endpoint =
                "https://amp.shazam.com/discovery/v5/en/US/android/-/tag/" + uuid1 + "/" + uuid2
                        + "?sync=true&webv3=true&sampling=true&connected=&shazamapiversion=v3"
                        + "&sharehub=true&video=v3";

        HttpURLConnection conn = null;
        try {
            long now = System.currentTimeMillis();
            JSONObject geo = new JSONObject()
                    .put("altitude", 300)
                    .put("latitude", 45)
                    .put("longitude", 2);
            JSONObject signature = new JSONObject()
                    .put("samplems", sig.sampleMs)
                    .put("timestamp", now)
                    .put("uri", sig.uri);
            JSONObject payload = new JSONObject()
                    .put("geolocation", geo)
                    .put("signature", signature)
                    .put("timestamp", now)
                    .put("timezone", TimeZone.getDefault().getID());

            conn = (HttpURLConnection) new URL(endpoint).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("Content-Language", "en_US");
            conn.setRequestProperty(
                    "User-Agent",
                    "Dalvik/2.1.0 (Linux; U; Android 14; Pixel 8 Build/UQ1A.240205.004)");

            try (OutputStreamWriter writer =
                         new OutputStreamWriter(conn.getOutputStream(), StandardCharsets.UTF_8)) {
                writer.write(payload.toString());
            }

            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                Log.w(TAG, "Shazam endpoint returned HTTP " + code);
                return null;
            }

            StringBuilder sb = new StringBuilder();
            try (BufferedReader reader =
                         new BufferedReader(
                                 new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    sb.append(line);
                }
            }

            JSONObject json = new JSONObject(sb.toString());
            JSONObject trackObj = json.optJSONObject("track");
            if (trackObj == null) return null;

            String title = trackObj.optString("title", "").trim();
            String artist = trackObj.optString("subtitle", "").trim();
            if (title.isEmpty()) return null;

            RecognizedTrack track = new RecognizedTrack();
            track.title = title;
            track.artist = artist.isEmpty() ? "Unknown Artist" : artist;
            track.recognitionState = 2; // On-demand / Cloud recognized
            track.mediaId = "shazam_" + Math.abs((title + ":" + track.artist).hashCode());
            track.kgId = track.mediaId;

            String url = trackObj.optString("url", "");
            if (url.isEmpty()) {
                JSONObject share = trackObj.optJSONObject("share");
                if (share != null) url = share.optString("href", "");
            }
            if (!url.isEmpty()) {
                track.playerUrls.add(url);
            }

            JSONObject images = trackObj.optJSONObject("images");
            String art = "";
            if (images != null) {
                art = images.optString("coverarthq", "").trim();
                if (art.isEmpty()) art = images.optString("coverart", "").trim();
            }
            if (art.isEmpty()) {
                JSONObject shareObj = trackObj.optJSONObject("share");
                if (shareObj != null) art = shareObj.optString("image", "").trim();
            }
            if (art.isEmpty() && images != null) {
                art = images.optString("background", "").trim();
            }
            if (art.startsWith("http://")) {
                art = "https://" + art.substring(7);
            }
            if (art.startsWith("https://")) {
                track.albumArtUrl = art;
            }

            JSONArray sections = trackObj.optJSONArray("sections");
            if (sections != null) {
                for (int i = 0; i < sections.length(); i++) {
                    JSONObject sec = sections.optJSONObject(i);
                    if (sec == null) continue;
                    JSONArray metadata = sec.optJSONArray("metadata");
                    if (metadata == null) continue;
                    for (int j = 0; j < metadata.length(); j++) {
                        JSONObject item = metadata.optJSONObject(j);
                        if (item != null && "Album".equalsIgnoreCase(item.optString("title"))) {
                            String albumText = item.optString("text", "").trim();
                            if (!albumText.isEmpty()) {
                                track.album = albumText;
                                break;
                            }
                        }
                    }
                    if (!track.album.isEmpty()) break;
                }
            }

            Log.i(TAG, "Shazam matched: " + track.title + " by " + track.artist);
            return track;
        } catch (Throwable t) {
            Log.e(TAG, "Shazam recognition failed", t);
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    @SuppressWarnings("unchecked")
    private static SignatureResult generateSignature(short[] samples) {
        double[][] fftOutputs = new double[RING_SIZE][NUM_BINS];
        int fftPos = 0;
        double[][] spreadFftOutputs = new double[RING_SIZE][NUM_BINS];
        int spreadPos = 0;
        int spreadWritten = 0;

        ArrayList<FrequencyPeak>[] peaksByBand = new ArrayList[4];
        for (int b = 0; b < 4; b++) {
            peaksByBand[b] = new ArrayList<>();
        }
        int totalPeaks = 0;

        double[] real = new double[FFT_SIZE];
        double[] imag = new double[FFT_SIZE];
        short[] ringBuffer = new short[FFT_SIZE];
        int ringPos = 0;

        int offset = 0;
        int numSamples = 0;
        while (offset + HOP_SIZE <= samples.length
                && ((double) numSamples / SAMPLE_RATE < MAX_TIME_SECONDS || totalPeaks < MAX_PEAKS)) {
            for (int i = 0; i < HOP_SIZE; i++) {
                ringBuffer[(ringPos + i) & (FFT_SIZE - 1)] = samples[offset + i];
            }
            ringPos = (ringPos + HOP_SIZE) & (FFT_SIZE - 1);
            offset += HOP_SIZE;
            numSamples += HOP_SIZE;

            for (int i = 0; i < FFT_SIZE; i++) {
                real[i] = ringBuffer[(ringPos + i) & (FFT_SIZE - 1)] * HANNING_WINDOW[i];
                imag[i] = 0.0;
            }

            fft(real, imag);

            double[] fftOut = fftOutputs[fftPos];
            for (int i = 0; i < NUM_BINS; i++) {
                double magSq = (real[i] * real[i] + imag[i] * imag[i]) / (1 << 17);
                fftOut[i] = Math.max(magSq, 1e-10);
            }
            fftPos = (fftPos + 1) & (RING_SIZE - 1);

            double[] spreadLast = fftOut.clone();
            for (int pos = 0; pos < NUM_BINS; pos++) {
                if (pos < NUM_BINS - 2) {
                    spreadLast[pos] = Math.max(
                            spreadLast[pos], Math.max(spreadLast[pos + 1], spreadLast[pos + 2]));
                }
                double maxValue = spreadLast[pos];
                for (int formerOffset : FORMER_SPREAD_OFFSETS) {
                    double[] formerOutput =
                            spreadFftOutputs[(spreadPos + formerOffset) & (RING_SIZE - 1)];
                    if (formerOutput[pos] > maxValue) {
                        maxValue = formerOutput[pos];
                    }
                    formerOutput[pos] = maxValue;
                }
            }
            spreadFftOutputs[spreadPos] = spreadLast;
            spreadPos = (spreadPos + 1) & (RING_SIZE - 1);
            spreadWritten++;

            if (spreadWritten >= 46) {
                double[] fftMinus46 = fftOutputs[(fftPos - 46) & (RING_SIZE - 1)];
                double[] fftMinus49 = spreadFftOutputs[(spreadPos - 49) & (RING_SIZE - 1)];

                for (int binPos = 10; binPos < 1015; binPos++) {
                    double peakVal = fftMinus46[binPos];
                    if (peakVal >= 1.0 / 64.0 && peakVal >= fftMinus49[binPos - 1]) {
                        double maxNeighbor = 0.0;
                        for (int neighborOffset : NEIGHBOR_OFFSETS) {
                            double neighborVal = fftMinus49[binPos + neighborOffset];
                            if (neighborVal > maxNeighbor) {
                                maxNeighbor = neighborVal;
                            }
                        }

                        if (peakVal > maxNeighbor) {
                            double maxAdjacent = maxNeighbor;
                            for (int otherOffset : OTHER_OFFSETS) {
                                double adjVal =
                                        spreadFftOutputs[(spreadPos + otherOffset) & (RING_SIZE - 1)]
                                                [binPos - 1];
                                if (adjVal > maxAdjacent) {
                                    maxAdjacent = adjVal;
                                }
                            }

                            if (peakVal > maxAdjacent) {
                                int fftNumber = spreadWritten - 46;
                                double peakMag =
                                        Math.log(Math.max(1.0 / 64.0, peakVal)) * 1477.3 + 6144.0;
                                double peakMagBefore =
                                        Math.log(Math.max(1.0 / 64.0, fftMinus46[binPos - 1]))
                                                * 1477.3
                                                + 6144.0;
                                double peakMagAfter =
                                        Math.log(Math.max(1.0 / 64.0, fftMinus46[binPos + 1]))
                                                * 1477.3
                                                + 6144.0;

                                double peakVar1 = peakMag * 2.0 - peakMagBefore - peakMagAfter;
                                if (peakVar1 > 0.0) {
                                    double peakVar2 =
                                            (peakMagAfter - peakMagBefore) * 32.0 / peakVar1;
                                    int correctedBin = (int) (binPos * 64 + peakVar2);
                                    double freqHz =
                                            correctedBin * (SAMPLE_RATE / 2.0 / 1024.0 / 64.0);

                                    int band = -1;
                                    if (freqHz >= 250.0 && freqHz < 520.0) band = 0;
                                    else if (freqHz >= 520.0 && freqHz < 1450.0) band = 1;
                                    else if (freqHz >= 1450.0 && freqHz < 3500.0) band = 2;
                                    else if (freqHz >= 3500.0 && freqHz <= 5500.0) band = 3;

                                    if (band >= 0) {
                                        int clampedMag = Math.max(0, Math.min(65535, (int) peakMag));
                                        int clampedBin = Math.max(0, Math.min(65535, correctedBin));
                                        peaksByBand[band].add(
                                                new FrequencyPeak(fftNumber, clampedMag, clampedBin));
                                        totalPeaks++;
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (totalPeaks < 8) return null;

        byte[] rawBytes = encodeSignature(numSamples, peaksByBand);
        String b64 = Base64.encodeToString(rawBytes, Base64.NO_WRAP);
        return new SignatureResult(
                "data:audio/vnd.shazam.sig;base64," + b64,
                (int) ((numSamples * 1000L) / SAMPLE_RATE));
    }

    private static byte[] encodeSignature(
            int numSamples, ArrayList<FrequencyPeak>[] peaksByBand) {
        ByteArrayOutputStream contents = new ByteArrayOutputStream();

        for (int band = 0; band < 4; band++) {
            ArrayList<FrequencyPeak> peaks = peaksByBand[band];
            if (peaks.isEmpty()) continue;

            ByteArrayOutputStream bandBuf = new ByteArrayOutputStream();
            int lastPass = 0;
            for (FrequencyPeak peak : peaks) {
                if (peak.fftPassNumber - lastPass >= 255) {
                    bandBuf.write(0xFF);
                    writeIntLE(bandBuf, peak.fftPassNumber);
                    lastPass = peak.fftPassNumber;
                }
                bandBuf.write((peak.fftPassNumber - lastPass) & 0xFF);
                writeShortLE(bandBuf, peak.peakMagnitude);
                writeShortLE(bandBuf, peak.correctedPeakFrequencyBin);
                lastPass = peak.fftPassNumber;
            }

            byte[] bandBytes = bandBuf.toByteArray();
            writeIntLE(contents, 0x60030040 + band);
            writeIntLE(contents, bandBytes.length);
            contents.write(bandBytes, 0, bandBytes.length);
            int pad = (4 - (bandBytes.length % 4)) % 4;
            for (int i = 0; i < pad; i++) contents.write(0);
        }

        byte[] contentBytes = contents.toByteArray();
        int bodySize = contentBytes.length + 8;

        ByteBuffer headerAndBody =
                ByteBuffer.allocate(48 + bodySize).order(ByteOrder.LITTLE_ENDIAN);
        headerAndBody.putInt(0xcafe2580);
        headerAndBody.putInt(0);
        headerAndBody.putInt(bodySize);
        headerAndBody.putInt(0x94119c00);
        headerAndBody.putInt(0);
        headerAndBody.putInt(0);
        headerAndBody.putInt(0);
        headerAndBody.putInt(SAMPLE_RATE_CODE << 27);
        headerAndBody.putInt(0);
        headerAndBody.putInt(0);
        headerAndBody.putInt(numSamples + (int) (SAMPLE_RATE * 0.24));
        headerAndBody.putInt((15 << 19) + 0x40000);

        headerAndBody.putInt(0x40000000);
        headerAndBody.putInt(bodySize);
        headerAndBody.put(contentBytes);

        byte[] result = headerAndBody.array();
        CRC32 crc = new CRC32();
        crc.update(result, 8, result.length - 8);
        ByteBuffer.wrap(result, 4, 4).order(ByteOrder.LITTLE_ENDIAN).putInt((int) crc.getValue());
        return result;
    }

    private static void writeIntLE(ByteArrayOutputStream out, int value) {
        out.write(value & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write((value >>> 16) & 0xFF);
        out.write((value >>> 24) & 0xFF);
    }

    private static void writeShortLE(ByteArrayOutputStream out, int value) {
        out.write(value & 0xFF);
        out.write((value >>> 8) & 0xFF);
    }

    private static void fft(double[] real, double[] imag) {
        int n = real.length;
        int j = 0;
        for (int i = 1; i < n; i++) {
            int bit = n >> 1;
            while ((j & bit) != 0) {
                j ^= bit;
                bit >>= 1;
            }
            j ^= bit;
            if (i < j) {
                double tr = real[i];
                real[i] = real[j];
                real[j] = tr;
                double ti = imag[i];
                imag[i] = imag[j];
                imag[j] = ti;
            }
        }

        for (int len = 2; len <= n; len <<= 1) {
            int halfLen = len >> 1;
            double angle = -2.0 * Math.PI / len;
            double wLenR = Math.cos(angle);
            double wLenI = Math.sin(angle);
            for (int i = 0; i < n; i += len) {
                double wR = 1.0;
                double wI = 0.0;
                for (int k = 0; k < halfLen; k++) {
                    double uR = real[i + k];
                    double uI = imag[i + k];
                    double vR = real[i + k + halfLen] * wR - imag[i + k + halfLen] * wI;
                    double vI = real[i + k + halfLen] * wI + imag[i + k + halfLen] * wR;
                    real[i + k] = uR + vR;
                    imag[i + k] = uI + vI;
                    real[i + k + halfLen] = uR - vR;
                    imag[i + k + halfLen] = uI - vI;
                    double nextWR = wR * wLenR - wI * wLenI;
                    wI = wR * wLenI + wI * wLenR;
                    wR = nextWR;
                }
            }
        }
    }
}
