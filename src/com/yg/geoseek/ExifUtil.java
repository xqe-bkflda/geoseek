package com.yg.geoseek;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;

/** Minimal JPEG/TIFF EXIF reader. Runs on API 23 without ExifInterface quirks. */
public final class ExifUtil {

    private final byte[] b;
    private final boolean little;
    private int ifd0 = 0;

    private ExifUtil(byte[] data, int tiffStart, boolean little) {
        this.b = data;
        this.little = little;
        if (tiffStart + 8 <= data.length) {
            this.ifd0 = tiffStart + u32(tiffStart + 4);
        }
    }

    public static Map<String, String> read(File f) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (f == null || !f.isFile() || f.length() > 64L * 1024 * 1024) return out;
        byte[] data = new byte[(int) f.length()];
        InputStream in = null;
        try {
            in = new FileInputStream(f);
            int off = 0;
            while (off < data.length) {
                int r = in.read(data, off, data.length - off);
                if (r < 0) break;
                off += r;
            }
        } catch (Throwable t) {
            return out;
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) {}
        }
        try {
            ExifUtil ex = locate(data);
            if (ex != null) ex.parse(out);
        } catch (Throwable ignored) {
        }
        out.put("_bytes", String.valueOf(f.length()));
        return out;
    }

    private static ExifUtil locate(byte[] d) {
        // JPEG: find APP1 with "Exif\0\0"
        if (d.length > 4 && (d[0] & 0xFF) == 0xFF && (d[1] & 0xFF) == 0xD8) {
            int i = 2;
            while (i + 4 < d.length) {
                if ((d[i] & 0xFF) != 0xFF) { i++; continue; }
                int marker = d[i + 1] & 0xFF;
                if (marker == 0xD8 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) { i += 2; continue; }
                int len = ((d[i + 2] & 0xFF) << 8) | (d[i + 3] & 0xFF);
                if (len < 2) return null;
                if (marker == 0xE1 && i + 10 < d.length
                        && d[i + 4] == 'E' && d[i + 5] == 'x' && d[i + 6] == 'i' && d[i + 7] == 'f'
                        && d[i + 8] == 0 && d[i + 9] == 0) {
                    int tiff = i + 10;
                    boolean le = d[tiff] == 'I' && d[tiff + 1] == 'I';
                    return new ExifUtil(d, tiff, le);
                }
                i += 2 + len;
            }
            return null;
        }
        // Bare TIFF
        if (d.length > 8 && ((d[0] == 'I' && d[1] == 'I') || (d[0] == 'M' && d[1] == 'M'))) {
            return new ExifUtil(d, 0, d[0] == 'I');
        }
        return null;
    }

    private int u16(int at) {
        if (at < 0 || at + 2 > b.length) return 0;
        int a = b[at] & 0xFF, c = b[at + 1] & 0xFF;
        return little ? (a | (c << 8)) : ((a << 8) | c);
    }

    private int u32(int at) {
        if (at < 0 || at + 4 > b.length) return 0;
        int a = b[at] & 0xFF, c = b[at + 1] & 0xFF, e = b[at + 2] & 0xFF, f = b[at + 3] & 0xFF;
        return little ? (a | (c << 8) | (e << 16) | (f << 24))
                      : ((a << 24) | (c << 16) | (e << 8) | f);
    }

    private void parse(Map<String, String> out) {
        int exifIfd = 0, gpsIfd = 0;
        int n = u16(ifd0);
        for (int k = 0; k < n && k < 512; k++) {
            int e = ifd0 + 2 + k * 12;
            int tag = u16(e);
            if (tag == 0x8769) exifIfd = u32(e + 8);
            else if (tag == 0x8825) gpsIfd = u32(e + 8);
        }
        readIfd(ifd0, out, false);
        if (exifIfd > 0) readIfd(exifIfd, out, false);
        if (gpsIfd > 0) readIfd(gpsIfd, out, true);
    }

    private void readIfd(int ifd, Map<String, String> out, boolean gps) {
        int n = u16(ifd);
        double lat = 0, lon = 0;
        String latRef = null, lonRef = null;
        String date = null, offset = null;
        for (int k = 0; k < n && k < 512; k++) {
            int e = ifd + 2 + k * 12;
            int tag = u16(e);
            int type = u16(e + 2);
            int count = u32(e + 4);
            int valAt = count * 4 <= 4 ? e + 8 : ifd0 + u32(e + 8);
            if (valAt <= 0 || valAt >= b.length) valAt = e + 8;
            try {
                if (gps) {
                    if (tag == 1) latRef = ascii(valAt, count);
                    else if (tag == 2) lat = rational3(valAt);
                    else if (tag == 3) lonRef = ascii(valAt, count);
                    else if (tag == 4) lon = rational3(valAt);
                    else if (tag == 5) out.put("GPSAltitude", String.format(java.util.Locale.US, "%.1f m", rational(valAt)));
                    else if (tag == 7) {
                        long t = u32(valAt);
                        out.put("GPSTime", String.format(java.util.Locale.US, "%02d:%02d:%02d",
                                (t >> 16) & 0xFF, (t >> 8) & 0xFF, t & 0xFF));
                    } else if (tag == 29) date = ascii(valAt, count);
                } else {
                    if (tag == 0x010F) out.put("Make", ascii(valAt, count));
                    else if (tag == 0x0110) out.put("Model", ascii(valAt, count));
                    else if (tag == 0x0131) out.put("Software", ascii(valAt, count));
                    else if (tag == 0x0132) out.put("DateTime", ascii(valAt, count));
                    else if (tag == 0x010E) out.put("Description", ascii(valAt, count));
                    else if (tag == 0x9003) date = ascii(valAt, count);
                    else if (tag == 0x9011) offset = ascii(valAt, count);
                    else if (tag == 0xA002) out.put("PixelX", String.valueOf(u32(valAt)));
                    else if (tag == 0xA003) out.put("PixelY", String.valueOf(u32(valAt)));
                    else if (tag == 0x829A) {
                        double s = rational(valAt);
                        if (s > 0) out.put("ExposureTime", s >= 1 ? String.format(java.util.Locale.US, "%.0fs", s) : "1/" + Math.round(1 / s) + "s");
                    } else if (tag == 0x829D) {
                        double f = rational(valAt);
                        if (f > 0) out.put("FNumber", "f/" + String.format(java.util.Locale.US, "%.1f", f));
                    } else if (tag == 0x8827) out.put("ISO", String.valueOf(u16(valAt)));
                    else if (tag == 0xA434) out.put("Lens", ascii(valAt, count));
                    else if (tag == 0x920A) {
                        double fl = rational(valAt);
                        if (fl > 0) out.put("FocalLength", String.format(java.util.Locale.US, "%.0fmm", fl));
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (gps) {
            if (lat != 0 && lon != 0) {
                double la = lat, lo = lon;
                if (latRef != null && latRef.trim().toUpperCase().startsWith("S")) la = -la;
                if (lonRef != null && lonRef.trim().toUpperCase().startsWith("W")) lo = -lo;
                out.put("GPS", String.format(java.util.Locale.US, "%.6f,%.6f", la, lo));
            }
            if (date != null) out.put("GPSDateStamp", date);
        }
        if (date != null) out.put("DateTimeOriginal", date);
        if (offset != null) out.put("OffsetTimeOriginal", offset);
    }

    private String ascii(int at, int count) {
        if (count <= 0 || at + count > b.length) count = Math.min(Math.max(count, 0), b.length - at);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < count && at + i < b.length; i++) {
            int c = b[at + i] & 0xFF;
            if (c == 0) break;
            sb.append(c >= 32 || c == 10 ? (char) c : ' ');
        }
        return sb.toString().trim();
    }

    private double rational(int at) {
        long num = u32(at) & 0xFFFFFFFFL;
        long den = u32(at + 4) & 0xFFFFFFFFL;
        if (den == 0) return 0;
        return (double) num / (double) den;
    }

    private double rational3(int at) {
        return rational(at) + rational(at + 8) / 60.0 + rational(at + 16) / 3600.0;
    }
}
