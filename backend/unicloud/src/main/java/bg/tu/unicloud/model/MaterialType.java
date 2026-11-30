package bg.tu.unicloud.model;

/**
 * Types of learning materials available in UniCloud.
 */
public enum MaterialType {
    NOTES,
    PRESENTATION,
    VIDEO_LINK,
    ASSIGNMENT,
    LITERATURE,
    /** UC-76: test data archive for an ASSIGNMENT in the same lesson. Always hidden from students. */
    ASSIGNMENT_TESTS
}

