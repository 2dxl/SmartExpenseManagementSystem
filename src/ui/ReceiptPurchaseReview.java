package ui;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import model.Payment;
import model.ReceiptItem;
import service.ReceiptPurchaseAnalyzer;

/** 원본 사진과 추출값을 비교·수정하는 확인 패널. */
final class ReceiptPurchaseReview extends JPanel {
    private static final long serialVersionUID = 1L;
    private final JTextField merchant, date, amount;
    private final DefaultTableModel items;
    private final JTable table;
    ReceiptPurchaseReview(ReceiptPurchaseAnalyzer.Draft draft,BufferedImage preview){
        super(new BorderLayout(10,10));
        merchant=new JTextField(draft.merchant);date=new JTextField(draft.dateTime.replace('T',' '));amount=new JTextField(draft.totalAmount);
        merchant.setName("purchaseMerchant");date.setName("purchaseDate");amount.setName("purchaseAmount");
        JPanel fields=new JPanel(new GridLayout(0,2,8,6));
        fields.add(new JLabel("가맹점"));fields.add(merchant);fields.add(new JLabel("결제일 (YYYY-MM-DD HH:mm)"));fields.add(date);
        fields.add(new JLabel("최종 결제금액 (정수 원)"));fields.add(amount);
        JPanel editor=new JPanel(new BorderLayout(6,6));editor.add(fields,BorderLayout.NORTH);
        items=new DefaultTableModel(new Object[]{"품목명","단가 (원)","수량","카테고리"},0);
        for(ReceiptItem item:draft.items)items.addRow(new Object[]{item.getItemName(),item.getUnitPrice(),item.getQuantity(),item.getCategory()});
        table=new JTable(items);table.setName("purchaseItems");table.putClientProperty("terminateEditOnFocusLost",true);
        JScrollPane scroll=new JScrollPane(table);scroll.setColumnHeaderView(table.getTableHeader());scroll.setPreferredSize(new Dimension(550,250));editor.add(scroll,BorderLayout.CENTER);
        JPanel buttons=new JPanel(new FlowLayout(FlowLayout.LEFT));JButton add=new JButton("품목 추가"),remove=new JButton("선택 품목 삭제");
        add.addActionListener(e->items.addRow(new Object[]{"","",1,"기타"}));
        remove.addActionListener(e->{if(table.isEditing())table.getCellEditor().cancelCellEditing();int row=table.getSelectedRow();if(row>=0)items.removeRow(row);});
        buttons.add(add);buttons.add(remove);editor.add(buttons,BorderLayout.SOUTH);add(editor,BorderLayout.CENTER);
        if(preview!=null){
            double scale=Math.min(280.0/preview.getWidth(),410.0/preview.getHeight());
            JLabel photo=new JLabel(new ImageIcon(preview.getScaledInstance(Math.max(1,(int)(preview.getWidth()*scale)),Math.max(1,(int)(preview.getHeight()*scale)),Image.SCALE_SMOOTH)));
            add(photo,BorderLayout.WEST);
        }
        JTextArea hint=new JTextArea("사진과 비교하여 모든 값을 확인·수정하세요. 읽지 못한 값은 직접 입력하세요.\n"
            +"날짜만 입력하면 00:00으로 기록합니다. 도표는 품목 합계, 총지출은 최종 결제금액을 사용합니다.\n"
            +"확인 후 새 구매를 등록하고 자동 저장합니다. 재시작 후 분석 불러오기로 이어서 보세요.");
        hint.setEditable(false);hint.setOpaque(false);add(hint,BorderLayout.SOUTH);
    }
    Payment confirmedPayment(){
        if(table.isEditing()&&!table.getCellEditor().stopCellEditing())throw new IllegalArgumentException("편집 중인 품목을 확인하세요.");
        List<ReceiptItem> values=new ArrayList<>();
        try{
            for(int i=0;i<items.getRowCount();i++)values.add(new ReceiptItem(cell(i,0),Long.parseLong(cell(i,1)),Integer.parseInt(cell(i,2)),cell(i,3)));
        }catch(NumberFormatException e){throw new IllegalArgumentException("품목 단가와 수량은 쉼표 없는 양의 정수로 입력하세요.");}
        return ReceiptPurchaseAnalyzer.confirmed(merchant.getText(),date.getText(),amount.getText(),values);
    }
    private String cell(int row,int col){Object value=items.getValueAt(row,col);return value==null?"":value.toString().trim();}
    static String duplicateDetails(Payment candidate,List<Payment> existing){
        java.util.List<service.DuplicatePaymentDetector.Warning> warnings=service.DuplicatePaymentDetector.find(java.util.Collections.singletonList(candidate),existing);
        return warnings.isEmpty()?"":warnings.get(0).reason;
    }
    static boolean duplicate(Payment candidate,List<Payment> existing){return !duplicateDetails(candidate,existing).isEmpty();}
    static Payment show(Component parent,ReceiptPurchaseAnalyzer.Draft draft,BufferedImage preview,List<Payment> existing){
        if(GraphicsEnvironment.isHeadless())return null;
        ReceiptPurchaseReview form=new ReceiptPurchaseReview(draft,preview);
        Object[] options={"확인 후 새 구매 추가","취소"};
        while(JOptionPane.showOptionDialog(parent,form,"영수증 사진 · 새 구매 확인",JOptionPane.DEFAULT_OPTION,JOptionPane.PLAIN_MESSAGE,null,options,options[0])==0){
            try{
                Payment payment=form.confirmedPayment();long itemTotal=0;for(ReceiptItem item:payment.getItems())itemTotal=Math.addExact(itemTotal,item.getAmount());
                String warning="";
                if(itemTotal!=payment.getTotalAmount())warning+="결제금액 "+payment.getTotalAmount()+"원 / 품목 합계 "+itemTotal+"원으로 차이가 있습니다.\n";
                if(duplicate(payment,existing))warning+="중복 의심: "+duplicateDetails(payment,existing)+"\n별도 구매인지 확인하세요.\n";
                if(!warning.isEmpty()&&JOptionPane.showConfirmDialog(parent,warning+"확인한 내용대로 새 구매를 추가할까요?","추가 확인",JOptionPane.YES_NO_OPTION,JOptionPane.WARNING_MESSAGE)!=JOptionPane.YES_OPTION)continue;
                return payment;
            }catch(RuntimeException e){JOptionPane.showMessageDialog(parent,e.getMessage(),"입력 확인",JOptionPane.WARNING_MESSAGE);}
        }
        return null;
    }
}
