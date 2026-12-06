package service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.YearMonth;
import java.util.List;
import model.Payment;

/** 실제 결제금액을 구매일의 달에 합산합니다. 품목 합계와 영수증 매칭 여부는 예산 계산에 영향을 주지 않습니다. */
public final class MonthlyBudgetAnalyzer {
    private MonthlyBudgetAnalyzer(){}
    public static final class Summary {
        public final YearMonth month;
        public final Long budget;
        public final long spent,remaining;
        public final BigDecimal usage;
        private Summary(YearMonth month,Long budget,long spent){
            this.month=month;this.budget=budget;this.spent=spent;
            remaining=budget==null?0:Math.subtractExact(budget,spent);
            usage=budget==null||budget==0?null:BigDecimal.valueOf(spent).multiply(BigDecimal.valueOf(100)).divide(BigDecimal.valueOf(budget),1,RoundingMode.HALF_UP);
        }
        public boolean isOver(){return budget!=null&&spent>budget;}
        public String usageText(){return budget==null?"미설정":budget==0?(spent==0?"0.0%":"예산 0원 초과"):usage.toPlainString()+"%";}
    }
    public static Summary summarize(YearMonth month,Long budget,List<Payment> payments){
        if(month==null||budget!=null&&budget<0)throw new IllegalArgumentException("예산 월과 0 이상의 금액을 확인하세요.");
        long spent=0;
        for(Payment payment:payments)if(YearMonth.from(payment.getDateTime()).equals(month))spent=Math.addExact(spent,payment.getTotalAmount());
        return summarize(month,budget,spent);
    }
    public static Summary summarize(YearMonth month,Long budget,long spent){
        if(month==null||budget!=null&&budget<0||spent<0)throw new IllegalArgumentException("월별 예산과 사용액을 확인하세요.");
        return new Summary(month,budget,spent);
    }
    public static java.util.Map<String,Long> totalsByMonth(List<Payment> payments){
        java.util.Map<String,Long> totals=new java.util.TreeMap<>();
        for(Payment p:payments)totals.merge(YearMonth.from(p.getDateTime()).toString(),p.getTotalAmount(),Math::addExact);
        return totals;
    }
    public static long parseAmount(String input){
        if(input==null||!input.trim().matches("[0-9]+"))throw new IllegalArgumentException("예산은 쉼표 없는 0 이상의 정수 원으로 입력하세요.");
        try{return Long.parseLong(input.trim());}catch(NumberFormatException e){throw new IllegalArgumentException("예산 금액이 너무 큽니다.");}
    }
}
