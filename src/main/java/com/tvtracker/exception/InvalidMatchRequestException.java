package com.tvtracker.exception;

public class InvalidMatchRequestException extends RuntimeException {
    public InvalidMatchRequestException(String message) {
        super(message);
    }
}
