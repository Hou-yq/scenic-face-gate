package com.scenicface.gate.web;

import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.UncheckedIOException;

/** Reads upload bytes into memory; empty/missing parts become null so the service reports IMAGE_REQUIRED. */
final class MultipartSupport {

    private MultipartSupport() {
    }

    static byte[] readBytes(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            return null;
        }
        try {
            return file.getBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read uploaded image bytes", e);
        }
    }
}
