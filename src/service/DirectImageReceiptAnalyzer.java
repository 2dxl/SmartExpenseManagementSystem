package service;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import llm.VisionLlmClient;
import model.Payment;

/** Tesseract/OCR 설치 없이 사진 한 번의 API 요청으로 품목을 추출합니다. */
public final class DirectImageReceiptAnalyzer {
    private final VisionLlmClient client;
    public DirectImageReceiptAnalyzer(VisionLlmClient client){this.client=Objects.requireNonNull(client);}
    public ImageReceiptAnalyzer.Result analyze(Payment payment,Path image)throws IOException{
        Objects.requireNonNull(payment);
        String response=client.askWithImage(ReceiptMatchingService.extractionPrompt(),
            "첨부된 영수증 사진의 실제 구매 품목을 읽어 품목 JSON 배열만 반환하세요. 사진에서 확인할 수 없는 정보는 만들지 마세요.",image);
        return new ImageReceiptAnalyzer.Result(response,ReceiptMatchingService.parseItemResponse(response));
    }
}
