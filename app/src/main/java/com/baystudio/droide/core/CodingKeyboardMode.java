package com.baystudio.droide.core;


public enum CodingKeyboardMode {
    COMPACT("compact", false),
    NO_CORRECTIONS("no_corrections", false),
    NORMAL("normal", true),
    CLASSIC("classic", false);

    
    public static final CodingKeyboardMode DEFAULT = COMPACT;

    private final String storageValue;
    private final boolean wordCorrections;

    CodingKeyboardMode(String storageValue, boolean wordCorrections) {
        this.storageValue = storageValue;
        this.wordCorrections = wordCorrections;
    }

    public String getStorageValue() { return storageValue; }
    /** Classic requests the key-event layout on the native editor and terminal views. */
    public boolean requestsRawInput() { return this == CLASSIC; }
    public boolean allowsWordCorrections() { return wordCorrections; }

    public static CodingKeyboardMode fromStoredValue(String value) {
        for (CodingKeyboardMode mode : values()) {
            if (mode.storageValue.equals(value)) return mode;
        }
        return DEFAULT;
    }
}
