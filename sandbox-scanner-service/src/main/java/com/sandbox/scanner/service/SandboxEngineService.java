package com.sandbox.scanner.service;

import com.sandbox.scanner.model.RiskLevel;
import com.sandbox.scanner.model.ScanResult;
import com.sandbox.scanner.model.ThreatFinding;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

@Service
public class SandboxEngineService {

    private static final String EICAR_SIGNATURE = "X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR";

    private final ExecutorService sandboxExecutor = Executors.newFixedThreadPool(4);

    @Value("${app.sandbox.timeout-ms}")
    private long timeoutMs;

    @Value("${app.sandbox.max-uncompressed-bytes}")
    private long maxUncompressedBytes;

    @Value("${app.sandbox.max-compression-ratio}")
    private double maxCompressionRatio;

    public ScanResult analyze(String filename, String declaredContentType, byte[] content) {
        long startNs = System.nanoTime();
        Future<ScanResult> task = sandboxExecutor.submit(() -> runIsolatedAnalysis(filename, declaredContentType, content, startNs));
        try {
            return task.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            task.cancel(true);
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
            return new ScanResult(
                    RiskLevel.MALICIOUS,
                    false,
                    declaredContentType,
                    List.of(new ThreatFinding("SANDBOX_TIMEOUT", RiskLevel.MALICIOUS, "Execution exceeded sandbox time limit")),
                    elapsedMs,
                    "Blocked due to sandbox timeout"
            );
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Sandbox execution interrupted", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("Sandbox execution failed", e.getCause());
        }
    }

    private ScanResult runIsolatedAnalysis(String filename, String declaredContentType, byte[] content, long startNs) {
        List<ThreatFinding> findings = new ArrayList<>();
        String detectedMime = detectMagicMime(content);
        String lowerName = filename.toLowerCase(Locale.ROOT);

        validateExtensionSpoofing(lowerName, detectedMime, findings);

        if ("application/zip".equals(detectedMime)) {
            inspectArchiveStructure(content, findings);
        }

        if ("application/pdf".equals(detectedMime) || lowerName.endsWith(".pdf")) {
            inspectPdfActiveContent(content, findings);
        }

        inspectPayloadSignatures(content, findings);

        RiskLevel overallRisk = resolveOverallRisk(findings);
        boolean clean = overallRisk != RiskLevel.MALICIOUS;
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
        String summary = findings.isEmpty()
                ? "No active threats or structural anomalies detected"
                : "Detected " + findings.size() + " finding(s) in isolated sandbox";

        return new ScanResult(overallRisk, clean, detectedMime, findings, elapsedMs, summary);
    }

    private String detectMagicMime(byte[] data) {
        if (data.length >= 2 && data[0] == 0x4D && data[1] == 0x5A) {
            return "application/x-dosexec";
        }
        if (data.length >= 4 && data[0] == 0x7F && data[1] == 0x45 && data[2] == 0x4C && data[3] == 0x46) {
            return "application/x-elf";
        }
        if (data.length >= 5 && data[0] == 0x25 && data[1] == 0x50 && data[2] == 0x44 && data[3] == 0x46 && data[4] == 0x2D) {
            return "application/pdf";
        }
        if (data.length >= 4 && data[0] == 0x50 && data[1] == 0x4B && data[2] == 0x03 && data[3] == 0x04) {
            return "application/zip";
        }
        if (data.length >= 4 && (data[0] & 0xFF) == 0x89 && data[1] == 0x50 && data[2] == 0x4E && data[3] == 0x47) {
            return "image/png";
        }
        if (data.length >= 3 && (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8 && (data[2] & 0xFF) == 0xFF) {
            return "image/jpeg";
        }

        return "text/plain";
    }

    private void validateExtensionSpoofing(String lowerName, String detectedMime, List<ThreatFinding> findings) {
        if ("application/x-dosexec".equals(detectedMime) || "application/x-elf".equals(detectedMime)) {
            findings.add(new ThreatFinding(
                    "EXECUTABLE_PAYLOAD_DISGUISED",
                    RiskLevel.MALICIOUS,
                    "Native binary executable header detected inside uploaded document"
            ));
            return;
        }
        if (lowerName.endsWith(".pdf") && !"application/pdf".equals(detectedMime)) {
            findings.add(new ThreatFinding(
                    "MIME_SPOOFING_PDF",
                    RiskLevel.MALICIOUS,
                    "File claims .pdf extension but magic bytes indicate " + detectedMime
            ));
        }
        if ((lowerName.endsWith(".docx") || lowerName.endsWith(".xlsx")) && !"application/zip".equals(detectedMime)) {
            findings.add(new ThreatFinding(
                    "MIME_SPOOFING_OOXML",
                    RiskLevel.MALICIOUS,
                    "File claims Office OpenXML extension but magic bytes indicate " + detectedMime
            ));
        }
    }

    private void inspectArchiveStructure(byte[] content, List<ThreatFinding> findings) {
        long totalUncompressed = 0L;
        byte[] buffer = new byte[4096];
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(content))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (Thread.currentThread().isInterrupted()) {
                    return;
                }
                String entryName = entry.getName().toLowerCase(Locale.ROOT);
                if (entryName.endsWith("vbaproject.bin")) {
                    findings.add(new ThreatFinding(
                            "OFFICE_VBA_MACRO",
                            RiskLevel.MALICIOUS,
                            "Embedded VBA macro binary detected: " + entry.getName()
                    ));
                }
                if (entryName.endsWith(".exe") || entryName.endsWith(".bat") || entryName.endsWith(".ps1") || entryName.endsWith(".vbs")) {
                    findings.add(new ThreatFinding(
                            "EMBEDDED_SCRIPT_IN_ARCHIVE",
                            RiskLevel.MALICIOUS,
                            "Executable or script entry inside archive: " + entry.getName()
                    ));
                }
                int read;
                while ((read = zis.read(buffer)) != -1) {
                    totalUncompressed += read;
                    if (totalUncompressed > maxUncompressedBytes) {
                        findings.add(new ThreatFinding(
                                "ZIP_BOMB_SIZE_LIMIT",
                                RiskLevel.MALICIOUS,
                                "Uncompressed archive payload exceeds sandbox limit"
                        ));
                        return;
                    }
                }
            }
            if (content.length > 0 && ((double) totalUncompressed / content.length) > maxCompressionRatio) {
                findings.add(new ThreatFinding(
                        "ZIP_BOMB_COMPRESSION_RATIO",
                        RiskLevel.MALICIOUS,
                        "Abnormal compression ratio detected"
                ));
            }
        } catch (Exception e) {
            findings.add(new ThreatFinding(
                    "CORRUPTED_ARCHIVE",
                    RiskLevel.SUSPICIOUS,
                    "Archive structure could not be cleanly parsed"
            ));
        }
    }

    private void inspectPdfActiveContent(byte[] content, List<ThreatFinding> findings) {
        String rawText = new String(content, StandardCharsets.ISO_8859_1);
        if (rawText.contains("/JavaScript") || rawText.contains("/JS ")) {
            findings.add(new ThreatFinding(
                    "PDF_EMBEDDED_JAVASCRIPT",
                    RiskLevel.MALICIOUS,
                    "PDF contains embedded JavaScript actions"
            ));
        }
        if (rawText.contains("/Launch")) {
            findings.add(new ThreatFinding(
                    "PDF_LAUNCH_ACTION",
                    RiskLevel.MALICIOUS,
                    "PDF contains external process /Launch action"
            ));
        }
        if (rawText.contains("/OpenAction") || rawText.contains("/AA")) {
            findings.add(new ThreatFinding(
                    "PDF_AUTO_TRIGGER_ACTION",
                    RiskLevel.SUSPICIOUS,
                    "PDF defines automatic trigger action (/OpenAction or /AA) requiring CDR sanitization"
            ));
        }
    }

    private void inspectPayloadSignatures(byte[] content, List<ThreatFinding> findings) {
        String utf8Text = new String(content, StandardCharsets.UTF_8);
        String lowerText = utf8Text.toLowerCase(Locale.ROOT);

        if (utf8Text.contains(EICAR_SIGNATURE)) {
            findings.add(new ThreatFinding(
                    "EICAR_TEST_SIGNATURE",
                    RiskLevel.MALICIOUS,
                    "Standard EICAR anti-malware test signature matched"
            ));
        }
        if (lowerText.contains("powershell -enc") || lowerText.contains("cmd.exe /c")) {
            findings.add(new ThreatFinding(
                    "COMMAND_INJECTION_PATTERN",
                    RiskLevel.MALICIOUS,
                    "Shell command execution signature detected"
            ));
        }
        if (lowerText.contains("<script>") || lowerText.contains("javascript:")) {
            findings.add(new ThreatFinding(
                    "EMBEDDED_WEB_SCRIPT",
                    RiskLevel.SUSPICIOUS,
                    "Inline script tag detected; requires CDR stripping"
            ));
        }
    }

    private RiskLevel resolveOverallRisk(List<ThreatFinding> findings) {
        if (findings.stream().anyMatch(f -> f.severity() == RiskLevel.MALICIOUS)) {
            return RiskLevel.MALICIOUS;
        }
        if (!findings.isEmpty()) {
            return RiskLevel.SUSPICIOUS;
        }
        return RiskLevel.SAFE;
    }

    @PreDestroy
    public void shutdown() {
        sandboxExecutor.shutdownNow();
    }
}