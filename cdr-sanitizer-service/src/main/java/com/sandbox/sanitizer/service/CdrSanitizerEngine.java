package com.sandbox.sanitizer.service;

import com.sandbox.sanitizer.model.SanitizationResult;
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

    private static final Pattern SCRIPT_TAG_PATTERN =
            Pattern.compile("(?is)<script[^>]*>.*?</script>");
    private static final Pattern INLINE_EVENT_PATTERN =
            Pattern.compile("(?i)\\s+on[a-z]+\\s*=\\s*(\"[^\"]*\"|'[^']*'|[^\\s>]+)");
    private static final Pattern JS_URI_PATTERN =
            Pattern.compile("(?i)javascript\\s*:");

    public SanitizationResult sanitize(String filename, String contentType, byte[] rawBytes) {
        String lowerName = filename.toLowerCase(Locale.ROOT);
        List<String> actions = new ArrayList<>();
        byte[] outputBytes;
        String strategy;

        if (lowerName.endsWith(".pdf") || "application/pdf".equalsIgnoreCase(contentType)) {
            strategy = "PDF_ACTIVE_ACTION_DISARM";
            outputBytes = sanitizePdf(rawBytes, actions);
        } else if (lowerName.endsWith(".docx") || lowerName.endsWith(".xlsx")
                || lowerName.endsWith(".pptx") || lowerName.endsWith(".zip")
                || "application/zip".equalsIgnoreCase(contentType)) {
            strategy = "ARCHIVE_STRUCTURAL_REBUILD";
            outputBytes = sanitizeZipArchive(rawBytes, actions);
        } else if (lowerName.endsWith(".png") || lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg")
                || "image/png".equalsIgnoreCase(contentType) || "image/jpeg".equalsIgnoreCase(contentType)) {
            strategy = "IMAGE_PIXEL_REENCODING";
            outputBytes = sanitizeImage(rawBytes, lowerName.endsWith(".png") ? "png" : "jpg", actions);
        } else {
            strategy = "TEXT_MARKUP_DISARM";
            outputBytes = sanitizeTextMarkup(rawBytes, actions);
        }

        if (actions.isEmpty()) {
            actions.add("VERIFIED_CLEAN_STRUCTURE_COPIED");
        }

        return new SanitizationResult(
                outputBytes,
                calculateSha256(outputBytes),
                strategy,
                actions,
                rawBytes.length,
                outputBytes.length
        );
    }

    private byte[] sanitizePdf(byte[] rawBytes, List<String> actions) {
        String sanitized = new String(rawBytes, StandardCharsets.ISO_8859_1);
        for (String token : List.of("/JavaScript", "/JS", "/OpenAction", "/AA", "/Launch", "/RichMedia")) {
            if (sanitized.contains(token)) {
                sanitized = sanitized.replace(token, "/CDR_STRIPPED");
                actions.add("NEUTRALIZED_" + token.substring(1).toUpperCase(Locale.ROOT));
            }
        }

        return sanitized.getBytes(StandardCharsets.ISO_8859_1);
    }

    private byte[] sanitizeZipArchive(byte[] rawBytes, List<String> actions) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(rawBytes));
             ZipOutputStream zos = new ZipOutputStream(baos)) {
            ZipEntry entry;
            byte[] buffer = new byte[4096];
            while ((entry = zis.getNextEntry()) != null) {
                String lowerEntry = entry.getName().toLowerCase(Locale.ROOT);
                if (lowerEntry.endsWith("vbaproject.bin")
                        || lowerEntry.endsWith(".exe")
                        || lowerEntry.endsWith(".bat")
                        || lowerEntry.endsWith(".ps1")
                        || lowerEntry.endsWith(".vbs")) {
                    actions.add("STRIPPED_ENTRY_" + entry.getName());
                    continue;
                }

                ZipEntry cleanEntry = new ZipEntry(entry.getName());
                zos.putNextEntry(cleanEntry);
                int len;
                while ((len = zis.read(buffer)) != -1) {
                    zos.write(buffer, 0, len);
                }
                zos.closeEntry();
            }
            actions.add("RECONSTRUCTED_CLEAN_ZIP_CONTAINER");
        } catch (Exception e) {
            actions.add("FALLBACK_RAW_COPY_AFTER_ARCHIVE_PARSE");
            return rawBytes;
        }

        return baos.toByteArray();
    }

    private byte[] sanitizeImage(byte[] rawBytes, String format, List<String> actions) {
        try (ByteArrayInputStream bais = new ByteArrayInputStream(rawBytes);
             ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            BufferedImage image = ImageIO.read(bais);
            if (image == null) {
                actions.add("IMAGE_DECODE_SKIPPED_PASS_THROUGH");
                return rawBytes;
            }
            ImageIO.write(image, format, baos);
            actions.add("STRIPPED_EXIF_AND_REENCODED_PIXELS_" + format.toUpperCase(Locale.ROOT));
            return baos.toByteArray();
        } catch (Exception e) {
            actions.add("IMAGE_REENCODE_FALLBACK");
            return rawBytes;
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