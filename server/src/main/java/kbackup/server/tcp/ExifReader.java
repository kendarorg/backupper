package kbackup.server.tcp;

import com.drew.imaging.ImageMetadataReader;
import com.drew.metadata.Metadata;
import com.drew.metadata.exif.ExifIFD0Directory;
import com.drew.metadata.exif.ExifSubIFDDirectory;

import java.nio.file.Path;
import java.time.ZoneId;
import java.util.Date;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;

/** Reads the EXIF capture date of photos (server side, plan 5.2). */
public final class ExifReader {
    private static final Set<String> EXT = Set.of("jpg", "jpeg", "jpe", "png", "tif", "tiff", "heic", "heif", "webp", "dng", "cr2", "nef", "arw", "orf", "rw2");

    private ExifReader() {}

    public static boolean isImage(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        int dot = n.lastIndexOf('.');
        return dot >= 0 && EXT.contains(n.substring(dot + 1));
    }

    /** @return capture time in epoch millis (naive EXIF time interpreted in {@code zone}), or null */
    public static Long captureMs(Path file, String name, ZoneId zone) {
        if (!isImage(name)) return null;
        try { return fromMetadata(ImageMetadataReader.readMetadata(file.toFile()), zone); } catch (Throwable ignored) { return null; }
    }

    /** Same, from the first bytes of a file held in memory (dry run). */
    public static Long captureMs(byte[] head, String name, ZoneId zone) {
        if (!isImage(name)) return null;
        try { return fromMetadata(ImageMetadataReader.readMetadata(new java.io.ByteArrayInputStream(head)), zone); } catch (Throwable ignored) { return null; }
    }

    private static Long fromMetadata(Metadata md, ZoneId zone) {
        try {
            TimeZone tz = TimeZone.getTimeZone(zone);
            ExifSubIFDDirectory sub = md.getFirstDirectoryOfType(ExifSubIFDDirectory.class);
            if (sub != null) {
                Date d = sub.getDateOriginal(tz);
                if (d == null) d = sub.getDateDigitized(tz);
                if (valid(d)) return d.getTime();
            }
            ExifIFD0Directory ifd0 = md.getFirstDirectoryOfType(ExifIFD0Directory.class);
            if (ifd0 != null) {
                Date d = ifd0.getDate(ExifIFD0Directory.TAG_DATETIME, tz);
                if (valid(d)) return d.getTime();
            }
        } catch (Throwable ignored) { }
        return null;
    }

    private static boolean valid(Date d) { return d != null && d.getTime() > 0; }
}
