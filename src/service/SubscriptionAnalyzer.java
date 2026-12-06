package service;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.math.BigDecimal;
import java.math.RoundingMode;
import llm.LlmClient;
import model.Payment;

/** C의 초안을 보완한 반복 결제 후보 탐지. 계약된 구독 여부를 확정하지 않습니다. */
public class SubscriptionAnalyzer {
    public SubscriptionAnalyzer() { }
    /** 기존 생성자 형태 유지. LLM 호출 없이 동일한 규칙으로 재현할 수 있습니다. */
    public SubscriptionAnalyzer(LlmClient unusedClient) { }

    public static final class Candidate {
        public final String merchant, cycle;
        public final long averageAmount;
        public final int paymentCount;
        public final LocalDate lastPaymentDate, nextExpectedDate;
        public final List<String> transactionIds;
        private Candidate(String merchant,String cycle,long averageAmount,List<Payment> payments,long nextDays){
            this.merchant=merchant;this.cycle=cycle;this.averageAmount=averageAmount;this.paymentCount=payments.size();
            lastPaymentDate=payments.get(payments.size()-1).getDateTime().toLocalDate();
            nextExpectedDate=lastPaymentDate.plusDays(nextDays);
            List<String> ids=new ArrayList<>();for(Payment p:payments)ids.add(p.getTransactionId());
            transactionIds=Collections.unmodifiableList(ids);
        }
    }
    public List<Candidate> findCandidates(List<Payment> payments) {
        Map<String,List<Payment>> groups=new TreeMap<>();
        if(payments!=null)for(Payment p:payments)if(p!=null)
            groups.computeIfAbsent(p.getMerchant().trim(),k->new ArrayList<>()).add(p);
        List<Candidate> results=new ArrayList<>();
        for(Map.Entry<String,List<Payment>> group:groups.entrySet()){
            List<Payment> sorted=group.getValue();
            sorted.sort(Comparator.comparing(Payment::getDateTime).thenComparing(Payment::getTransactionId));
            if(sorted.size()<2)continue;
            boolean monthly=true,weekly=true,similar=true;
            long first=sorted.get(0).getTotalAmount();
            long allowed=Math.max(500L,BigDecimal.valueOf(first).movePointLeft(1).setScale(0,RoundingMode.HALF_UP).longValueExact());
            BigDecimal amountSum=BigDecimal.valueOf(first);
            long sumGaps=0;
            for(int i=1;i<sorted.size();i++){
                Payment p=sorted.get(i);
                long days=ChronoUnit.DAYS.between(sorted.get(i-1).getDateTime().toLocalDate(),p.getDateTime().toLocalDate());
                monthly &= days>=25&&days<=35;
                weekly &= days>=6&&days<=8;
                sumGaps=Math.addExact(sumGaps,days);
                // 인접 금액끼리만 비교하면 점진적 가격 상승을 놓칠 수 있으므로 첫 금액에 고정합니다.
                long diff=Math.abs(p.getTotalAmount()-first);
                similar &= diff<=allowed;
                amountSum=amountSum.add(BigDecimal.valueOf(p.getTotalAmount()));
            }
            if(similar&&(monthly||weekly)){
                long average=amountSum.divide(BigDecimal.valueOf(sorted.size()),0,RoundingMode.HALF_UP).longValueExact();
                long averageDays=Math.round((double)sumGaps/(sorted.size()-1));
                results.add(new Candidate(group.getKey(),monthly?"월간":"주간",average,sorted,averageDays));
            }
        }
        return Collections.unmodifiableList(results);
    }
    public String detectSubscriptions(List<Payment> payments) {
        if(payments==null||payments.stream().noneMatch(p->p!=null))
            return "[구독 후보 분석] 분석할 결제 내역이 없습니다.";
        List<Candidate> candidates=findCandidates(payments);
        StringBuilder report=new StringBuilder("[구독 후보 분석 · 불러온 전체 기간]\n");
        if(candidates.isEmpty())report.append("조건을 만족하는 구독 후보가 없습니다.\n");
        for(Candidate c:candidates){
            report.append(String.format(Locale.KOREA,"- %s | 평균 %,d원 | %s 후보 | 다음 예상 결제일: %s (%d회 확인)%n",
                c.merchant,c.averageAmount,c.cycle,c.nextExpectedDate,c.paymentCount));
            if(c.paymentCount==2)report.append("  결제 2회로 확인한 후보입니다. 추가 이력을 확인하세요.\n");
        }
        report.append("\n기준: 동일 가맹점 2회 이상, 모든 인접 간격이 월간 25~35일 또는 주간 6~8일.\n")
            .append("금액은 첫 결제 기준 ±10% 또는 ±500원 중 큰 범위 이내입니다.\n")
            .append("예상일은 마지막 결제일에 평균 간격을 더한 추정치이며 실제 청구일이 아닙니다.\n")
            .append("후보는 구독 확정이 아니며, 일반 반복 구매도 포함될 수 있습니다. Java 규칙 분석이며 LLM은 호출하지 않습니다.");
        return report.toString();
    }
}
