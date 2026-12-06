package ocr;

import java.io.IOException;
import java.nio.file.Path;

@FunctionalInterface
public interface ReceiptOcr {
    String extractText(Path image) throws IOException;
}
