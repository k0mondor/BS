package com.bs.approval.domain.ocr;

public interface OcrEngine {
    OcrStore.Recognition recognize(String contentType,byte[] content);
    final class Failure extends RuntimeException {
        private final boolean terminal;
        private final String code;
        public Failure(String code,boolean terminal) { super(code); this.code=code; this.terminal=terminal; }
        public String code() { return code; }
        public boolean terminal() { return terminal; }
    }
    final class Unavailable extends RuntimeException {}
}
