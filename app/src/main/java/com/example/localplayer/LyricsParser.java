package com.example.localplayer;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileReader;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class LyricsParser {

    public static final class SyncedLyrics {
        public final int[] syncLyricsTimestamps;
        public final String[] syncLyricsLines;
        public final boolean isSynced;

        public SyncedLyrics(int[] timestampsMs, String[] lines, boolean isSynced) {
            this.syncLyricsTimestamps = timestampsMs;
            this.syncLyricsLines = lines;
            this.isSynced = isSynced;
        }

        public int findActiveLineIndex(int currentPosMs) {
            if (!isSynced || syncLyricsTimestamps == null || syncLyricsTimestamps.length == 0) {
                return -1;
            }
            int lo = 0;
            int hi = syncLyricsTimestamps.length - 1;
            int ans = -1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (syncLyricsTimestamps[mid] <= currentPosMs) {
                    ans = mid;
                    lo = mid + 1;
                } else {
                    hi = mid - 1;
                }
            }
            return ans;
        }
    }

    private static final Pattern TIME_TAG_PATTERN =
            Pattern.compile("\\[(\\d{1,2}):(\\d{2})(?:[.:](\\d{2,3}))?\\]");

    public static SyncedLyrics loadLyrics(String audioFilePath) {
        if (audioFilePath == null || audioFilePath.isEmpty()) {
            return null;
        }

        SyncedLyrics sidecar = loadSidecarLrc(audioFilePath);
        if (sidecar != null) {
            return sidecar;
        }

        String embedded = extractEmbeddedLyrics(audioFilePath);
        if (embedded != null && !embedded.trim().isEmpty()) {
            return parseRawLyricsText(embedded);
        }

        return null;
    }

    private static SyncedLyrics loadSidecarLrc(String audioFilePath) {
        int dot = audioFilePath.lastIndexOf('.');
        if (dot <= 0) return null;
        File lrcFile = new File(audioFilePath.substring(0, dot) + ".lrc");
        if (!lrcFile.exists() || !lrcFile.isFile()) return null;

        StringBuilder sb = new StringBuilder();
        BufferedReader br = null;
        try {
            br = new BufferedReader(new FileReader(lrcFile));
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
        } catch (Exception ignored) {
            return null;
        } finally {
            if (br != null) {
                try {
                    br.close();
                } catch (Exception ignored) {
                }
            }
        }
        return parseRawLyricsText(sb.toString());
    }

    public static SyncedLyrics parseRawLyricsText(String rawText) {
        if (rawText == null || rawText.trim().isEmpty()) return null;

        String[] rawLines = rawText.split("\\r?\\n");
        final List<long[]> entries = new ArrayList<>();
        final List<String> textStore = new ArrayList<>();
        List<String> plainLines = new ArrayList<>();

        for (String rawLine : rawLines) {
            String trimmed = rawLine.trim();
            if (trimmed.isEmpty()) continue;

            Matcher m = TIME_TAG_PATTERN.matcher(trimmed);
            List<Integer> lineTimes = new ArrayList<>();
            int lastTagEnd = 0;

            while (m.find()) {
                int min = Integer.parseInt(m.group(1));
                int sec = Integer.parseInt(m.group(2));
                String frac = m.group(3);
                int ms = 0;
                if (frac != null) {
                    ms = (frac.length() == 2) ? Integer.parseInt(frac) * 10 : Integer.parseInt(frac);
                }
                lineTimes.add((min * 60 + sec) * 1000 + ms);
                lastTagEnd = m.end();
            }

            if (!lineTimes.isEmpty()) {
                String lyricText = trimmed.substring(lastTagEnd).trim();
                if (lyricText.isEmpty()) {
                    lyricText = "♪";
                }
                int textIndex = textStore.size();
                textStore.add(lyricText);
                for (int ts : lineTimes) {
                    entries.add(new long[]{ts, textIndex});
                }
            } else if (!trimmed.startsWith("[")) {
                plainLines.add(trimmed);
            }
        }

        if (!entries.isEmpty()) {
            Collections.sort(entries, new Comparator<long[]>() {
                @Override
                public int compare(long[] a, long[] b) {
                    return Long.compare(a[0], b[0]);
                }
            });

            int count = entries.size();
            int[] timestamps = new int[count];
            String[] lines = new String[count];
            for (int i = 0; i < count; i++) {
                timestamps[i] = (int) entries.get(i)[0];
                lines[i] = textStore.get((int) entries.get(i)[1]);
            }
            return new SyncedLyrics(timestamps, lines, true);
        }

        if (!plainLines.isEmpty()) {
            int count = plainLines.size();
            int[] dummyTs = new int[count];
            String[] lines = plainLines.toArray(new String[count]);
            return new SyncedLyrics(dummyTs, lines, false);
        }

        return null;
    }

    private static String extractEmbeddedLyrics(String filePath) {
        String lower = filePath.toLowerCase(Locale.US);
        File file = new File(filePath);
        if (!file.exists() || !file.isFile()) return null;

        int maxBytes = (int) Math.min(file.length(), 262_144L);
        byte[] buf = new byte[maxBytes];
        FileInputStream fis = null;
        try {
            fis = new FileInputStream(file);
            int read = fis.read(buf, 0, maxBytes);
            if (read <= 16) return null;

            if (lower.endsWith(".mp3")) {
                return extractId3v2Uslt(buf, read);
            } else if (lower.endsWith(".flac") || lower.endsWith(".ogg")) {
                return extractVorbisLyrics(buf, read);
            }
        } catch (Exception ignored) {
        } finally {
            if (fis != null) {
                try {
                    fis.close();
                } catch (Exception ignored) {
                }
            }
        }
        return null;
    }

    private static String extractId3v2Uslt(byte[] data, int len) {
        if (len < 10 || data[0] != 'I' || data[1] != 'D' || data[2] != '3') return null;
        int version = data[3] & 0xFF;
        int tagSize = ((data[6] & 0x7F) << 21)
                | ((data[7] & 0x7F) << 14)
                | ((data[8] & 0x7F) << 7)
                | (data[9] & 0x7F);
        int limit = Math.min(len, 10 + tagSize);
        int pos = 10;

        while (pos + 10 <= limit) {
            if (data[pos] == 0) break;
            String frameId = new String(data, pos, 4, Charset.forName("ISO-8859-1"));
            int frameSize;
            if (version >= 4) {
                frameSize = ((data[pos + 4] & 0x7F) << 21)
                        | ((data[pos + 5] & 0x7F) << 14)
                        | ((data[pos + 6] & 0x7F) << 7)
                        | (data[pos + 7] & 0x7F);
            } else {
                frameSize = ((data[pos + 4] & 0xFF) << 24)
                        | ((data[pos + 5] & 0xFF) << 16)
                        | ((data[pos + 6] & 0xFF) << 8)
                        | (data[pos + 7] & 0xFF);
            }
            pos += 10;
            if (frameSize <= 0 || pos + frameSize > limit) break;

            if ("USLT".equals(frameId) && frameSize > 5) {
                int encoding = data[pos] & 0xFF;
                int textStart = pos + 4;
                int frameEnd = pos + frameSize;

                if (encoding == 1 || encoding == 2) {
                    while (textStart + 1 < frameEnd) {
                        if (data[textStart] == 0 && data[textStart + 1] == 0) {
                            textStart += 2;
                            break;
                        }
                        textStart += 2;
                    }
                    Charset cs = (encoding == 1) ? Charset.forName("UTF-16") : Charset.forName("UTF-16BE");
                    return new String(data, textStart, Math.max(0, frameEnd - textStart), cs).trim();
                } else {
                    while (textStart < frameEnd && data[textStart] != 0) {
                        textStart++;
                    }
                    if (textStart < frameEnd) textStart++;
                    Charset cs = (encoding == 3) ? Charset.forName("UTF-8") : Charset.forName("ISO-8859-1");
                    return new String(data, textStart, Math.max(0, frameEnd - textStart), cs).trim();
                }
            }
            pos += frameSize;
        }
        return null;
    }

    private static String extractVorbisLyrics(byte[] data, int len) {
        String ascii = new String(data, 0, len, Charset.forName("ISO-8859-1"));
        String upper = ascii.toUpperCase(Locale.US);
        int idx = upper.indexOf("LYRICS=");
        if (idx < 4) {
            idx = upper.indexOf("UNSYNCEDLYRICS=");
            if (idx < 4) return null;
        }
        int entryLen = (data[idx - 4] & 0xFF)
                | ((data[idx - 3] & 0xFF) << 8)
                | ((data[idx - 2] & 0xFF) << 16)
                | ((data[idx - 1] & 0xFF) << 24);
        int eqPos = ascii.indexOf('=', idx);
        if (eqPos < 0 || entryLen <= 0 || idx + entryLen > len) return null;
        int start = eqPos + 1;
        int byteLen = (idx + entryLen) - start;
        if (byteLen <= 0) return null;
        return new String(data, start, byteLen, Charset.forName("UTF-8")).trim();
    }
}
