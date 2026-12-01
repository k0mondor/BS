package com.bs.approval;

import com.bs.approval.domain.travel.TravelFailure;
import com.bs.approval.domain.travel.UploadRules;
import com.bs.approval.infrastructure.travel.LocalPrivateFiles;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class UploadRulesTest {
    private final byte[] pdf = "%PDF-1.4\nexample\n%%EOF".getBytes(StandardCharsets.US_ASCII);

    @Test
    void rejectsSpoofedTypesNamesEmptyAndOversizedFiles() {
        assertDoesNotThrow(() -> UploadRules.validate("proof.pdf", "application/pdf", pdf, 100));
        assertThrows(TravelFailure.class, () -> UploadRules.validate("proof.png", "image/png", pdf, 100));
        assertThrows(TravelFailure.class, () -> UploadRules.validate("proof.pdf", "text/html", pdf, 100));
        assertThrows(TravelFailure.class, () -> UploadRules.validate("../proof.pdf", "application/pdf", pdf, 100));
        assertThrows(TravelFailure.class, () -> UploadRules.validate("proof\r\n.pdf", "application/pdf", pdf, 100));
        assertThrows(TravelFailure.class, () -> UploadRules.validate("proof.pdf", "application/pdf", new byte[0], 100));
        assertThrows(TravelFailure.class, () -> UploadRules.validate("proof.pdf", "application/pdf", pdf, 5));
    }

    @Test
    void storageRejectsPathTraversalAndNeverOverwritesExistingObjects(@TempDir Path directory) {
        var files = new LocalPrivateFiles(directory.toString(), 100);
        assertThrows(IllegalArgumentException.class, () -> files.read("../secret"));
        String id = java.util.UUID.randomUUID().toString();
        files.write(id, pdf);
        assertThrows(com.bs.approval.domain.travel.StorageFailure.class, () -> files.write(id, new byte[] {1}));
        assertArrayEquals(pdf, files.read(id));
    }
}
