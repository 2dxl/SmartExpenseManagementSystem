package ui;

import java.awt.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import model.Payment;
import service.ManualExpenseService;

/** 상품마다 한 건씩 입력하는 창. 영수증 연결 전에도 입력 품목을 보존합니다. */
final class ManualExpenseForm extends JPanel {
    private static final long serialVersionUID=1L;
    private final JTextField merchant=new JTextField(),date=new JTextField(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))),
        itemName=new JTextField(),price=new JTextField(),quantity=new JTextField("1");
    private final JComboBox<String> category=new JComboBox<>(new String[]{"식비","음료","생활용품","미용","교육·도서","교통","문화·여가","기타"});
    private final JLabel total=new JLabel("0원");
    ManualExpenseForm(){
        super(new BorderLayout(10,10));setBorder(BorderFactory.createEmptyBorder(8,8,8,8));
        JPanel fields=new JPanel(new GridLayout(0,2,12,9));
        addField(fields,"상품명",itemName,"manualItemName");addField(fields,"가맹점",merchant,"manualMerchant");
        addField(fields,"구매일 YYYY-MM-DD HH:mm",date,"manualDate");addField(fields,"단가 원",price,"manualUnitPrice");
        addField(fields,"수량",quantity,"manualQuantity");addField(fields,"카테고리",category,"manualCategory");
        addField(fields,"지출 합계 단가 × 수량",total,"manualTotal");category.setSelectedItem("기타");
        add(fields,BorderLayout.CENTER);
        JTextArea hint=new JTextArea("상품을 하나씩 별도 지출로 등록합니다. 영수증과 API 키가 없어도 사용할 수 있습니다.\n"
            +"입력한 품목은 총지출·최근 구매·도표에 반영되며 영수증 미확인으로 표시됩니다.\n"
            +"날짜만 입력하면 00:00입니다. 금액과 수량은 쉼표 없는 양의 정수를 입력하세요.");
        hint.setEditable(false);hint.setOpaque(false);hint.setFont(new Font("Dialog",Font.PLAIN,12));add(hint,BorderLayout.SOUTH);
        DocumentListener change=new DocumentListener(){public void insertUpdate(DocumentEvent e){amount();}public void removeUpdate(DocumentEvent e){amount();}public void changedUpdate(DocumentEvent e){amount();}};
        price.getDocument().addDocumentListener(change);quantity.getDocument().addDocumentListener(change);
    }
    private void addField(JPanel fields,String label,JComponent field,String name){field.setName(name);fields.add(new JLabel(label));fields.add(field);}
    private void amount(){
        try{long p=Long.parseLong(price.getText().trim());int q=Integer.parseInt(quantity.getText().trim());if(p<=0||q<=0)throw new IllegalArgumentException();total.setText(String.format(java.util.Locale.KOREA,"%,d원",Math.multiplyExact(p,(long)q)));}
        catch(RuntimeException e){total.setText("단가와 수량을 확인하세요");}
    }
    Payment confirmedPayment(){return ManualExpenseService.create(merchant.getText(),date.getText(),itemName.getText(),price.getText(),quantity.getText(),String.valueOf(category.getSelectedItem()));}
    static Payment show(Component parent,java.util.List<Payment> existing){
        if(GraphicsEnvironment.isHeadless())return null;
        ManualExpenseForm form=new ManualExpenseForm();Object[] buttons={"지출 등록","취소"};
        while(JOptionPane.showOptionDialog(parent,form,"지출 직접 입력",JOptionPane.DEFAULT_OPTION,JOptionPane.PLAIN_MESSAGE,null,buttons,buttons[0])==0){
            try{
                Payment payment=form.confirmedPayment();
                if(ReceiptPurchaseReview.duplicate(payment,existing)&&JOptionPane.showConfirmDialog(parent,
                    "중복 의심: "+ReceiptPurchaseReview.duplicateDetails(payment,existing)+"\n별도 지출로 등록할까요?","중복 가능성 확인",JOptionPane.YES_NO_OPTION,JOptionPane.WARNING_MESSAGE)!=JOptionPane.YES_OPTION)continue;
                return payment;
            }catch(RuntimeException e){JOptionPane.showMessageDialog(parent,e.getMessage(),"입력 확인",JOptionPane.WARNING_MESSAGE);}
        }
        return null;
    }
}
