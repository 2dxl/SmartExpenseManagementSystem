package service;

import java.text.Normalizer;
import java.util.*;
import model.Payment;
import model.ReceiptItem;

/** 의심 내역을 안내할 뿐, 같은 금액의 정상 구매를 자동으로 삭제하지 않습니다. 인덱스로 전체 쌍 비교를 피합니다. */
public final class DuplicatePaymentDetector {
    private DuplicatePaymentDetector(){}
    public static final class Warning {
        public final int index,previousIndex;
        public final Payment payment,compared;
        public final String reason;
        Warning(int index,int previousIndex,Payment payment,Payment compared,String reason){this.index=index;this.previousIndex=previousIndex;this.payment=payment;this.compared=compared;this.reason=reason;}
        public boolean withinFile(){return previousIndex>=0;}
    }
    private static String normalize(String value){return Normalizer.normalize(value,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replaceAll("\\s+","");}
    private static String dayKey(Payment p){return p.getDateTime().toLocalDate()+"|"+p.getTotalAmount()+"|"+normalize(p.getMerchant());}
    private static String approvalKey(Payment p){return p.getApprovalNumber().isEmpty()?null:p.getDateTime().toLocalDate()+"|"+p.getApprovalNumber();}
    private static final class Ref {final Payment p;final int index;Ref(Payment p,int index){this.p=p;this.index=index;}}
    private static final class Index {
        final Map<String,Ref> ids=new HashMap<>(),approvals=new HashMap<>(),days=new HashMap<>();
        void add(Payment p,int i){Ref ref=new Ref(p,i);ids.putIfAbsent(p.getTransactionId(),ref);String a=approvalKey(p);if(a!=null)approvals.putIfAbsent(a,ref);days.putIfAbsent(dayKey(p),ref);}
        Ref match(Payment p){Ref r=ids.get(p.getTransactionId());if(r==null&&approvalKey(p)!=null)r=approvals.get(approvalKey(p));return r!=null?r:days.get(dayKey(p));}
    }
    public static List<Warning> find(List<Payment> incoming,List<Payment> existing){
        Index old=new Index(),batch=new Index();for(Payment p:existing)old.add(p,-1);
        List<Warning> warnings=new ArrayList<>();
        for(int i=0;i<incoming.size();i++){
            Payment p=incoming.get(i);Ref r=batch.match(p);if(r==null)r=old.match(p);
            if(r!=null)warnings.add(new Warning(i,r.index,p,r.p,reason(p,r.p)));
            batch.add(p,i);
        }
        return Collections.unmodifiableList(warnings);
    }
    public static String reason(Payment a,Payment b){
        StringJoiner text=new StringJoiner(" · ");
        if(a.getTransactionId().equals(b.getTransactionId()))text.add("결제번호 동일");
        if(!a.getApprovalNumber().isEmpty()&&a.getApprovalNumber().equals(b.getApprovalNumber()))text.add("원본 승인/거래번호 동일");
        if(dayKey(a).equals(dayKey(b)))text.add("가맹점·날짜·금액 동일");
        if(a.getDateTime().equals(b.getDateTime()))text.add("결제시각 동일");
        else text.add("결제시각 다름: 별도 구매 가능");
        if(!a.getItems().isEmpty()&&!b.getItems().isEmpty())text.add(fingerprint(a).equals(fingerprint(b))?"품목·단가·수량 동일":"품목 다름: 원본 확인 필요");
        if(a.getTotalAmount()!=b.getTotalAmount())text.add("금액 다름: 원본 확인 필요");
        return text.toString();
    }
    private static List<String> fingerprint(Payment p){List<String> items=new ArrayList<>();for(ReceiptItem i:p.getItems())items.add(normalize(i.getItemName())+"|"+i.getUnitPrice()+"|"+i.getQuantity());Collections.sort(items);return items;}
    /** 별도 구매로 유지한 동일 번호의 행에도 고유 내부 ID를 부여하되 원본 승인번호는 보존합니다. */
    public static List<Payment> uniqueIds(List<Payment> payments){
        Set<String> ids=new HashSet<>();List<Payment> result=new ArrayList<>();
        for(Payment p:payments){if(ids.add(p.getTransactionId()))result.add(p);else{Payment copy=p.copyWithId("IMPORT-"+UUID.randomUUID());if(copy.getApprovalNumber().isEmpty())copy.setApprovalNumber(p.getTransactionId());ids.add(copy.getTransactionId());result.add(copy);}}
        return result;
    }
}
