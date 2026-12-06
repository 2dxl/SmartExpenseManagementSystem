package ui;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import model.Payment;
import parser.CsvPaymentParser;
import llm.LlmClient;
import service.ReceiptMatchingService;
import service.SmallPaymentAnalyzer;
import service.SubscriptionAnalyzer;
import java.util.function.Supplier;

/** A CSV → B TXT 품목 추출(선택) → C 규칙 분석 → D 화면을 연결합니다. */
public final class GuiWorkflow {
    private GuiWorkflow() { }
    @FunctionalInterface interface PaymentReview {List<Payment> review(List<Payment> payments)throws IOException;}
    private static String receiptKey(Payment p){return p.getApprovalNumber().isEmpty()?p.getTransactionId():p.getApprovalNumber();}
    /** GUI의 LLM 모드에서만 호출됩니다. TXT 입력이 확인된 뒤 클라이언트를 만듭니다. */
    public static MainFrame.AnalysisResult analyzeReceipts(Path csv, Path receiptDir, long threshold,
            Supplier<LlmClient> clientFactory) throws IOException {
        return analyzeReceipts(csv,receiptDir,threshold,clientFactory,payments->payments);
    }
    static MainFrame.AnalysisResult analyzeReceipts(Path csv,Path receiptDir,long threshold,
            Supplier<LlmClient> clientFactory,PaymentReview review)throws IOException{
        if(receiptDir==null||!Files.isDirectory(receiptDir))
            throw new IOException("영수증 TXT 파일이 있는 폴더를 선택하세요.");
        MainFrame.AnalysisResult loaded=readCsv(csv,receiptDir,threshold,review);
        Path base=receiptDir.toAbsolutePath().normalize();
        int available=0;
        for(Payment p:loaded.payments){
            String id=receiptKey(p);
            // B 서비스가 결제번호를 파일명으로 사용하므로 하위/상위 경로는 허용하지 않습니다.
            if(id.contains("/")||id.contains("\\"))
                throw new IOException("결제번호에는 경로 구분자를 사용할 수 없습니다: "+id);
            Path text=base.resolve(id+".txt");
            if(Files.isRegularFile(text))available++;
        }
        if(available==0)throw new IOException("결제번호와 같은 이름의 TXT가 없습니다. 예: DEMO-001.txt. 사진만으로는 품목을 추출할 수 없습니다.");
        LlmClient client=clientFactory.get();
        for(Payment payment:loaded.payments){
            Payment target=payment.getTransactionId().equals(receiptKey(payment))?payment:payment.copyWithId(receiptKey(payment));
            new ReceiptMatchingService(client).matchReceipts(java.util.Collections.singletonList(target),base);
            if(target!=payment&&target.isMatched())payment.attachItems(target.getItems());
        }
        int matched=0;
        StringBuilder details=new StringBuilder();
        for(Payment p:loaded.payments){
            if(p.isMatched()){
                matched++;
                long itemTotal=0;
                for(model.ReceiptItem item:p.getItems())itemTotal=Math.addExact(itemTotal,item.getAmount());
                details.append(p.getTransactionId()).append(": 품목 연결 ").append(p.getItems().size()).append("개");
                if(itemTotal!=p.getTotalAmount())details.append(" · 금액 확인 필요 (CSV ").append(p.getTotalAmount())
                    .append("원 / 품목 ").append(itemTotal).append("원)");
            }else if(Files.isRegularFile(base.resolve(receiptKey(p)+".txt"))){
                details.append(p.getTransactionId()).append(": 추출 실패 · API 설정/응답 형식을 확인하세요");
            }else details.append(p.getTransactionId()).append(": TXT 없음 · 미매칭 유지");
            details.append('\n');
        }
        String summary="[영수증 텍스트 LLM 분석 · 전체 기간]\n결제 "+loaded.payments.size()+"건 / TXT "+available+
            "건 / 품목 연결 "+matched+"건 / 추출 실패 "+(available-matched)+"건 / TXT 없음 "+(loaded.payments.size()-available)+"건\n"+
            "파일명과 결제번호를 기준으로 연결했습니다. 날짜·가맹점·금액으로 자동 검증한 결과는 아닙니다.\n"+
            "총지출은 CSV 결제금액, 도표는 추출된 품목 금액을 기준으로 합니다.\n\n"+details;
        return summarize(loaded.payments,threshold,loaded.receiptImages,summary);
    }
    public static MainFrame.AnalysisResult readCsv(Path csv, Path receiptDir, long threshold) throws IOException {
        return readCsv(csv,receiptDir,threshold,payments->payments);
    }
    static MainFrame.AnalysisResult readCsv(Path csv,Path receiptDir,long threshold,PaymentReview review)throws IOException{
        if(!Files.isRegularFile(csv))throw new IOException("결제 CSV 파일을 선택하세요: "+csv);
        if(threshold<0)throw new IllegalArgumentException("소액 기준은 0 이상이어야 합니다.");
        if(receiptDir!=null&&Files.exists(receiptDir)&&!Files.isDirectory(receiptDir))throw new IOException("영수증 경로는 폴더여야 합니다.");
        List<Payment> payments=service.DuplicatePaymentDetector.uniqueIds(review.review(new CsvPaymentParser().parse(csv)));
        Map<String,Path> images=new HashMap<>();
        for(Payment p:payments){
            // 파일명이 결제번호와 정확히 같을 때만 원본 경로를 지정합니다. 품목 추출/금액 매칭은 아닙니다.
            if(receiptDir!=null&&Files.isDirectory(receiptDir)){
                Path base=receiptDir.toAbsolutePath().normalize();
                for(String ext:new String[]{".png",".jpg",".jpeg",".PNG",".JPG",".JPEG"}){
                    Path candidate=base.resolve(receiptKey(p)+ext).normalize();
                    if(candidate.getParent()!=null&&candidate.getParent().equals(base)&&Files.isRegularFile(candidate)){
                        images.put(p.getTransactionId(),candidate);break;
                    }
                }
            }
        }
        return summarize(payments,threshold,images,"");
    }
    static MainFrame.AnalysisResult summarize(List<Payment> payments,long threshold,Map<String,Path> images,String receiptNotes){
        String small="[불러온 전체 기간 기준]\n"+new SmallPaymentAnalyzer(threshold).analyzePattern(payments);
        if(!receiptNotes.isEmpty())small+="\n\n"+receiptNotes;
        return new MainFrame.AnalysisResult(payments,small,new SubscriptionAnalyzer().detectSubscriptions(payments),images,receiptNotes);
    }

}
