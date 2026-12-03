package com.baystudio.droide.core;


public enum CodingKeyboardMode {
    COMPACT("compact", false),
    NO_CORRECTIONS("no_corrections", false),
    NORMAL("normal", true);

    
    public static final CodingKeyboardMode DEFAULT = COMPACT;

    private final String storageValue;
    private final boolean wordCorrections;

    CodingKeyboardMode(String storageValue, boolean wordCorrections) {
        this.storageValue = storageValue;
        this.wordCorrections = wordCorrections;
    }

    public String getStorageValue() { return storageValue; }
    /** Kept for callers of the original keyboard preference API. All modes now accept text IMEs. */
    @Deprecated
    public boolean requestsRawInput() { return false; }
    public boolean allowsWordCorrections() { return wordCorrections; }

    public static CodingKeyboardMode fromStoredValue(String value) {
        for (CodingKeyboardMode mode : values()) {
            if (mode.storageValue.equals(value)) return mode;
        }
        return DEFAULT;
    }
}
