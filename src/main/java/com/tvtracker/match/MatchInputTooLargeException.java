package com.tvtracker.match;

public class MatchInputTooLargeException extends RuntimeException {
    public MatchInputTooLargeException() {
        super("Stage B fixed profile and candidate input exceeds the configured token budget");
    }
}
