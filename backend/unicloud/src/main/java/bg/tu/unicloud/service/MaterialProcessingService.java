package bg.tu.unicloud.service;

import bg.tu.unicloud.model.MaterialVersion;
import bg.tu.unicloud.model.ProcessingStatus;
import bg.tu.unicloud.storage.StorageService;
import lombok.Builder;
import lombok.Value;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * UC-74: processing function that runs right after a material file is stored -
 * extracts PDF text (Apache PDFBox) and video metadata (ffprobe), so the uploaded
 * file can become PUBLISHED with content the search endpoint (UC-31) can find.
 *
 * <p>UC-58 (serverless "wake on upload" infrastructure) and the async trigger it
 * implies are not built yet, so this runs synchronously in the upload request.
 * Swapping the call site for an async/webhook trigger later does not require
 * changing this service.</p>
 */
@Slf4j
@Service
public class MaterialProcessingService {

    private static final String MIME_PDF = "application/pdf";
    private static final String MIME_MP4 = "video/mp4";

    private final StorageService storageService;
    private final String ffprobeCommand;

    public MaterialProcessingService(
            StorageService storageService,
            @org.springframework.beans.factory.annotation.Value("${processing.ffprobe-command:ffprobe}") String ffprobeCommand) {
        this.storageService = storageService;
        this.ffprobeCommand = ffprobeCommand;
    }

    @Value
    @Builder
    public static class ProcessingResult {
        ProcessingStatus status;
        String extractedText;
        Integer pageCount;
        Integer durationSeconds;
        String error;

        static ProcessingResult published() {
            return ProcessingResult.builder().status(ProcessingStatus.PUBLISHED).build();
        }

        static ProcessingResult rejected(String error) {
            return ProcessingResult.builder().status(ProcessingStatus.REJECTED).error(error).build();
        }
    }

    /**
     * Only materials with a locally stored file are processed; URL-referenced
     * versions (e.g. an external video link) have nothing for this function to read.
     */
    public ProcessingResult process(MaterialVersion version) {
        if (version.getStoragePath() == null || version.getStoragePath().isBlank()) {
            return ProcessingResult.published();
        }

        String mimeType = version.getMimeType();
        try {
            if (MIME_PDF.equals(mimeType)) {
                return processPdf(version);
            }
            if (MIME_MP4.equals(mimeType)) {
                return processVideo(version);
            }
            return ProcessingResult.published();
        } catch (Exception e) {
            log.error("UC-74 processing failed for material version {}: {}", version.getId(), e.getMessage(), e);
            return ProcessingResult.rejected(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
        }
    }

    private ProcessingResult processPdf(MaterialVersion version) throws IOException {
        Resource resource = storageService.loadAsResource(version.getStoragePath());
        byte[] bytes;
        try (InputStream in = resource.getInputStream()) {
            bytes = in.readAllBytes();
        }

        try (PDDocument document = Loader.loadPDF(bytes)) {
            String text = new PDFTextStripper().getText(document);
            int pageCount = document.getNumberOfPages();
            log.info("UC-74: extracted {} chars / {} pages from PDF version {}", text.length(), pageCount, version.getId());
            return ProcessingResult.builder()
                    .status(ProcessingStatus.PUBLISHED)
                    .extractedText(text)
                    .pageCount(pageCount)
                    .build();
        } catch (IOException e) {
            return ProcessingResult.rejected("Невалиден или повреден PDF файл: " + e.getMessage());
        }
    }

    private ProcessingResult processVideo(MaterialVersion version) throws IOException {
        Resource resource = storageService.loadAsResource(version.getStoragePath());
        Path tempFile = Files.createTempFile("uc74-video-", ".mp4");
        try {
            try (InputStream in = resource.getInputStream()) {
                Files.copy(in, tempFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }

            ProcessBuilder processBuilder = new ProcessBuilder(
                    ffprobeCommand, "-v", "error",
                    "-show_entries", "format=duration",
                    "-of", "default=noprint_wrappers=1:nokey=1",
                    tempFile.toAbsolutePath().toString());
            processBuilder.redirectErrorStream(false);

            Process process;
            try {
                process = processBuilder.start();
            } catch (IOException e) {
                // ffprobe binary itself is missing from this environment - degrade gracefully
                // instead of rejecting a perfectly valid upload because of a missing tool.
                log.warn("UC-74: ffprobe not available ({}), publishing video without duration metadata", e.getMessage());
                return ProcessingResult.published();
            }

            String output;
            try (InputStream in = process.getInputStream()) {
                output = new String(in.readAllBytes()).trim();
            }
            boolean finished = process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return ProcessingResult.rejected("ffprobe надвиши лимита от 30 секунди.");
            }

            if (process.exitValue() != 0 || output.isBlank()) {
                return ProcessingResult.rejected("ffprobe не може да прочете видео метаданни (невалиден файл).");
            }

            int durationSeconds = (int) Math.round(Double.parseDouble(output));
            log.info("UC-74: extracted duration={}s from video version {}", durationSeconds, version.getId());
            return ProcessingResult.builder()
                    .status(ProcessingStatus.PUBLISHED)
                    .durationSeconds(durationSeconds)
                    .build();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ProcessingResult.rejected("Обработката е прекъсната.");
        } catch (NumberFormatException e) {
            return ProcessingResult.rejected("ffprobe върна невалидна продължителност.");
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }
}
