package com.coldstorage.simulator;

import java.util.Locale;

/** Các kiểu message sai cố ý để thử phản ứng của server. */
public enum BadKind {
    /** Dòng không phải JSON, kỳ vọng INVALID_JSON. */
    JSON,
    /** v = 2, kỳ vọng UNSUPPORTED_VERSION (fatal). */
    VERSION,
    /** type lạ, kỳ vọng UNKNOWN_TYPE. */
    TYPE,
    /** temperature = 75, kỳ vọng VALUE_OUT_OF_RANGE. */
    RANGE;

    public static BadKind parse(String text) {
        try {
            return valueOf(text.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid fault kind \"" + text + "\" (choose: json, version, type, range)");
        }
    }
}
