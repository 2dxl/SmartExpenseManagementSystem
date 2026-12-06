package service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.UUID;
import model.Payment;
import model.ReceiptItem;

/** 영수증·LLM 없이 사용자가 입력한 상품 1개를 독립된 지출로 등록합니다. */
public final class ManualExpenseService {
    private ManualExpenseService(){}
    public static Payment create(String merchant,String date,String itemName,String price,String quantity,String category){
        String enteredDate=text(date,"구매일").replace(' ','T');LocalDateTime time;
        try{time=enteredDate.length()==10?LocalDate.parse(enteredDate).atStartOfDay():LocalDateTime.parse(enteredDate);}
        catch(RuntimeException e){throw new IllegalArgumentException("구매일은 YYYY-MM-DD 또는 YYYY-MM-DD HH:mm 형식으로 입력하세요.");}
        long unit;int count;
        try{unit=Long.parseLong(text(price,"단가"));count=Integer.parseInt(text(quantity,"수량"));}
        catch(NumberFormatException e){throw new IllegalArgumentException("단가와 수량은 쉼표 없는 양의 정수로 입력하세요.");}
        ReceiptItem item=new ReceiptItem(text(itemName,"상품명"),unit,count,text(category,"카테고리"));
        long total;
        try{total=item.getAmount();}catch(ArithmeticException e){throw new IllegalArgumentException("단가와 수량의 곱이 너무 큽니다.");}
        return Payment.manual("MANUAL-"+UUID.randomUUID(),time,text(merchant,"가맹점"),total,Collections.singletonList(item));
    }
    private static String text(String value,String field){if(value==null||value.trim().isEmpty())throw new IllegalArgumentException(field+"을(를) 입력하세요.");return value.trim();}
}
