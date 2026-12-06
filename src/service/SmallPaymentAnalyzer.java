package service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import llm.LlmClient;
import model.Payment;

/** C의 초안을 보완한 소액 통계. 숫자는 Java로 계산하며 LLM을 호출하지 않습니다. */
public class SmallPaymentAnalyzer {
    private final long smallThreshold;

    public SmallPaymentAnalyzer(long smallThreshold) {
        if(smallThreshold<0)throw new IllegalArgumentException("소액 기준은 0 이상이어야 합니다.");
        this.smallThreshold=smallThreshold;
    }
    /** 기존 생성자 형태 유지. 현재 규칙 분석에는 LLM 클라이언트가 필요 없습니다. */
    public SmallPaymentAnalyzer(long smallThreshold, LlmClient unusedClient) {this(smallThreshold);}

    public List<Payment> filterSmallPayments(List<Payment> payments) {
        List<Payment> small=new ArrayList<>();
        if(payments!=null)for(Payment p:payments)if(p!=null&&p.getTotalAmount()<=smallThreshold)small.add(p);
        return small;
    }
    public String analyzePattern(List<Payment> payments) {
        List<Payment> valid=new ArrayList<>();
        if(payments!=null)for(Payment p:payments)if(p!=null)valid.add(p);
        if(valid.isEmpty())return "[소액 결제 분석] 분석할 결제 내역이 없습니다.";
        List<Payment> small=filterSmallPayments(valid);
        long total=0,smallTotal=0;
        for(Payment p:valid)total=Math.addExact(total,p.getTotalAmount());
        Map<String,Long> counts=new TreeMap<>();
        for(Payment p:small){
            smallTotal=Math.addExact(smallTotal,p.getTotalAmount());
            String merchant=p.getMerchant().trim();
            if(!merchant.isEmpty())counts.merge(merchant,1L,Math::addExact);
        }
        String merchants=counts.entrySet().stream()
            .sorted(Map.Entry.<String,Long>comparingByValue(Comparator.reverseOrder()).thenComparing(Map.Entry.comparingByKey()))
            .limit(3).map(e->e.getKey()+"("+e.getValue()+"건)")
            .collect(java.util.stream.Collectors.joining(", "));
        return String.format(Locale.KOREA,
            "[소액 결제 분석 · 기준 %,d원 이하]%n- 건수: %d건 / 전체 %d건%n- 합계: %,d원 (전체 지출의 %.1f%%)%n- 주요 가맹점: %s%nJava 규칙·통계 분석이며 LLM을 호출하지 않습니다.",
            smallThreshold,small.size(),valid.size(),smallTotal,total==0?0.0:smallTotal*100.0/total,merchants.isEmpty()?"없음":merchants);
    }
}
