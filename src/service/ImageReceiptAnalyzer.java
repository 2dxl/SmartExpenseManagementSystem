package service;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Supplier;
import llm.LlmClient;
import model.Payment;
import model.ReceiptItem;
import ocr.ReceiptOcr;

/** 사진→로컬 OCR→기존 학교 텍스트 LLM. 성공 전에는 결제 모델을 변경하지 않습니다. */
public final class ImageReceiptAnalyzer {
    private final ReceiptOcr ocr;
    private final Supplier<LlmClient> llm;
    public ImageReceiptAnalyzer(ReceiptOcr ocr,Supplier<LlmClient> llm){this.ocr=Objects.requireNonNull(ocr);this.llm=Objects.requireNonNull(llm);}
    public static final class Result {
        public final String text;
        public final List<ReceiptItem> items;
        public final long itemTotal;
        public Result(String text,List<ReceiptItem> items){
            if(text==null||text.isBlank()||items==null||items.isEmpty())throw new IllegalArgumentException("추출한 글자와 품목이 필요합니다.");
            long total=0;for(ReceiptItem item:items)total=Math.addExact(total,Objects.requireNonNull(item).getAmount());
            this.text=text;this.items=Collections.unmodifiableList(new ArrayList<>(items));this.itemTotal=total;
        }
    }
    public Result analyze(Payment payment,Path image)throws IOException{
        Objects.requireNonNull(payment);
        String text=ocr.extractText(image);
        if(text==null||text.isBlank())throw new IOException("사진에서 글자를 찾지 못했습니다.");
        if(text.length()>16000)throw new IOException("인식 글자가 너무 많습니다. 영수증 한 장만 선택하세요.");
        List<ReceiptItem> items=new ReceiptMatchingService(llm.get()).extractItems(text);
        return new Result(text,items);
    }
}
