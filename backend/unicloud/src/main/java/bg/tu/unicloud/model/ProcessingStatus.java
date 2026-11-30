package bg.tu.unicloud.model;

/**
 * Processing lifecycle of a material's current file (UC-74).
 * Materials with no file to process (video links, plain notes) go straight to PUBLISHED.
 */
public enum ProcessingStatus {
    UPLOADED,
    PROCESSING,
    PUBLISHED,
    REJECTED
}
