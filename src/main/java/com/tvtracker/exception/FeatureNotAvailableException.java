package com.tvtracker.exception;

public class FeatureNotAvailableException extends RuntimeException {
    public FeatureNotAvailableException() {
        super("FEATURE_NOT_AVAILABLE");
    }
}
