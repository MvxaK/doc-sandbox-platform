package com.sandbox.sanitizer.service;

import com.sandbox.sanitizer.model.SanitizationResult;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

@Service
public class CdrSanitizerEngine {

    private static final List<String> PDF_TOKENS = List.of(
            "/JavaScript", "/JS", "/OpenAction", "/AA", "/Launch", "/RichMedia"
    );
    private static final List<String> BLOCKED_ARCHIVE_SUFFIXES = List.of(
            "vbaproject.bin", ".exe", ".bat", ".ps1", ".vbs"
    );
    private static final Pattern SCRIPT_TAG_PATTERN = Pattern.compile("(?is)<script[^>]*>.*?</script>");
    private static final Pattern INLINE_EVENT_PATTERN = Pattern.compile(
            "(?i)\\s+on[a-z]+\\s*=\\s*(\"[^\"]*\"|'[^']*'|[^\\s>]+)"
    );
    private static final Pattern JS_URI_PATTERN = Pattern.compile("(?i)javascript\\s*:");
    private static final int MAX_ARCHIVE_ENTRIES = 1000;

    @Value("${app.cdr.max-archive-bytes}")
    private long maxArchiveBytes;

    public SanitizationResult sanitize(String filename, String contentType, byte[] rawBytes) {
        String lowerName = filename.toLowerCase(Locale.ROOT);
        List<String> actions = new ArrayList<>();
        String strategy;
        byte[] outputBytes;

        if (lowerName.endsWith(".pdf") || "application/pdf".equalsIgnoreCase(contentType)) {
            strategy = "PDF_ACTIVE_ACTION_DISARM";
            outputBytes = sanitizePdf(rawBytes, actions);
        } else if (isArchive(lowerName, contentType)) {
            strategy = "ARCHIVE_STRUCTURAL_REBUILD";
            outputBytes = sanitizeArchive(rawBytes, actions);
        } else if (isImage(lowerName, contentType)) {
            strategy = "IMAGE_PIXEL_REENCODING";
            outputBytes = sanitizeImage(rawBytes, lowerName, actions);
        } else {
            strategy = "TEXT_MARKUP_DISARM";
            outputBytes = sanitizeTextMarkup(rawBytes, actions);
        }

        if (actions.isEmpty()) {
            actions.add("VERIFIED_CLEAN_STRUCTURE_COPIED");
        }

        String sanitizedSha256 = outputBytes.length > 0 ? calculateSha256(outputBytes) : "";

        return new SanitizationResult(
                outputBytes,
                sanitizedSha256,
                strategy,
                actions,
                rawBytes.length,
                outputBytes.length
        );
    }

    private boolean isArchive(String lowerName, String contentType) {
        return lowerName.endsWith(".docx") || lowerName.endsWith(".xlsx") || lowerName.endsWith(".pptx") || lowerName.endsWith(".zip") || "application/zip".equalsIgnoreCase(contentType);
    }

    private boolean isImage(String lowerName, String contentType) {
        return lowerName.endsWith(".png") || lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg") || "image/png".equalsIgnoreCase(contentType) || "image/jpeg".equalsIgnoreCase(contentType);
    }

    private byte[] sanitizePdf(byte[] rawBytes, List<String> actions) {
        String sanitized = new String(rawBytes, StandardCharsets.ISO_8859_1);
        for (String token : PDF_TOKENS) {
            if (sanitized.contains(token)) {
                sanitized = sanitized.replace(token, "/CDR_STRIPPED");
                actions.add("NEUTRALIZED_" + token.substring(1).toUpperCase(Locale.ROOT));
            }
        }
        return sanitized.getBytes(StandardCharsets.ISO_8859_1);
    }

    private byte[] sanitizeArchive(byte[] rawBytes, List<String> actions) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        long totalWritten = 0L;
        int entryCount = 0;
        byte[] buffer = new byte[4096];

        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(rawBytes));
             ZipOutputStream zos = new ZipOutputStream(baos)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (++entryCount > MAX_ARCHIVE_ENTRIES) {
                    throw new IllegalStateException("Archive exceeds max entry count");
                }
                String rawName = entry.getName();
                String lowerEntry = rawName.toLowerCase(Locale.ROOT);
                if (rawName.contains("..") || rawName.startsWith("/") || rawName.contains("\\") || rawName.contains(":")) {
                    actions.add("STRIPPED_UNSAFE_PATH_" + rawName);
                    continue;
                }
                if (isBlockedEntry(lowerEntry)) {
                    actions.add("STRIPPED_ENTRY_" + rawName);
                    continue;
                }

                zos.putNextEntry(new ZipEntry(rawName));
                int len;
                while ((len = zis.read(buffer)) != -1) {
                    totalWritten += len;
                    if (totalWritten > maxArchiveBytes) {
                        throw new IllegalStateException("Archive exceeds max size limit");
                    }
                    zos.write(buffer, 0, len);
                }
                zos.closeEntry();
            }
            actions.add("RECONSTRUCTED_CLEAN_ZIP_CONTAINER");
            return baos.toByteArray();
        } catch (Exception e) {
            actions.add("ARCHIVE_SANITIZATION_FAILED");
            return new byte[0];
        }
    }

    private boolean isBlockedEntry(String lowerEntry) {
        for (String suffix : BLOCKED_ARCHIVE_SUFFIXES) {
            if (lowerEntry.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    private byte[] sanitizeImage(byte[] rawBytes, String lowerName, List<String> actions) {
        String format = lowerName.endsWith(".png") ? "png" : "jpeg";
        try (ByteArrayInputStream bais = new ByteArrayInputStream(rawBytes);
             ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            BufferedImage image = ImageIO.read(bais);
            if (image == null) {
                actions.add("IMAGE_DECODE_FAILED");
                return new byte[0];
            }
            ImageIO.write(image, format, baos);
            actions.add("STRIPPED_EXIF_AND_REENCODED_PIXELS_" + format.toUpperCase(Locale.ROOT));
            return baos.toByteArray();
        } catch (Exception e) {
            actions.add("IMAGE_REENCODE_FAILED");
            return new byte[0];
        }
    }

    private byte[] sanitizeTextMarkup(byte[] rawBytes, List<String> actions) {
        String original = new String(rawBytes, StandardCharsets.UTF_8);
        String sanitized = SCRIPT_TAG_PATTERN.matcher(original).replaceAll("");
        if (!sanitized.equals(original)) {
            actions.add("REMOVED_INLINE_SCRIPT_TAGS");
        }

        String withoutHandlers = INLINE_EVENT_PATTERN.matcher(sanitized).replaceAll("");
        if (!withoutHandlers.equals(sanitized)) {
            actions.add("REMOVED_DOM_EVENT_HANDLERS");
            sanitized = withoutHandlers;
        }

        String withoutJsUri = JS_URI_PATTERN.matcher(sanitized).replaceAll("blocked:");
        if (!withoutJsUri.equals(sanitized)) {
            actions.add("NEUTRALIZED_JAVASCRIPT_URI");
            sanitized = withoutJsUri;
        }

        return sanitized.getBytes(StandardCharsets.UTF_8);
    }

    private String calculateSha256(byte[] content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", e);
        }
    }
}