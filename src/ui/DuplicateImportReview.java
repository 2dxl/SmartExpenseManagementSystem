package ui;

import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import model.Payment;
import service.DuplicatePaymentDetector.Warning;

/** CSV 교체 전에 의심 행을 선택합니다. 현재 목록과의 일치는 교체 시 합산되지 않으므로 기본 유지합니다. */
final class DuplicateImportReview {
    static final class Form extends JPanel {
        final DefaultTableModel model;
        final List<Payment> incoming;
        final List<Warning> warnings;
        private final JTextArea details=new JTextArea(4,80);
        Form(List<Payment> incoming,List<Warning> warnings){
            super(new BorderLayout(8,8));this.incoming=incoming;this.warnings=warnings;
            JTextArea hint=new JTextArea("중복 의심 행만 표시합니다. 체크한 행을 가져오며, 의심되지 않은 행은 그대로 가져옵니다.\n"
                +"CSV는 현재 목록을 교체합니다. 기존 내역과 겹치는 행은 기본 유지, CSV 내부 중복 행은 기본 해제했습니다.\n"
                +"같은 날 같은 금액의 별도 구매일 수 있습니다. 비교 근거를 확인한 뒤 선택하세요.");
            hint.setEditable(false);hint.setOpaque(false);hint.setLineWrap(true);hint.setWrapStyleWord(true);hint.setRows(3);add(hint,BorderLayout.NORTH);
            model=new DefaultTableModel(new String[]{"가져오기","CSV 순번","결제 일시","가맹점","금액(원)","비교 대상","비교 근거"},0){
                public boolean isCellEditable(int r,int c){return c==0;}
                public Class<?> getColumnClass(int c){return c==0?Boolean.class:c==1?Integer.class:c==4?Long.class:String.class;}
            };
            for(Warning w:warnings)model.addRow(new Object[]{!w.withinFile(),w.index+1,w.payment.getDateTime().toString(),w.payment.getMerchant(),w.payment.getTotalAmount(),w.withinFile()?"CSV "+(w.previousIndex+1)+"번째 내역":"현재 가계부 · "+w.compared.getTransactionId(),w.reason});
            JTable table=new JTable(model);table.setName("duplicateReviewTable");table.setRowHeight(30);table.setAutoCreateRowSorter(true);
            table.getColumnModel().getColumn(6).setPreferredWidth(410);table.getColumnModel().getColumn(0).setPreferredWidth(65);
            table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);int[] widths={75,80,155,140,100,180,440};for(int i=0;i<widths.length;i++)table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
            JScrollPane scroll=new JScrollPane(table);scroll.setColumnHeaderView(table.getTableHeader());scroll.setPreferredSize(new Dimension(1000,300));add(scroll,BorderLayout.CENTER);
            JPanel controls=new JPanel(new FlowLayout(FlowLayout.LEFT));JButton keep=new JButton("의심 행 모두 선택"),skip=new JButton("의심 행 모두 해제");
            keep.addActionListener(e->select(true));skip.addActionListener(e->select(false));controls.add(keep);controls.add(skip);
            details.setName("duplicateDetails");details.setEditable(false);details.setLineWrap(true);details.setWrapStyleWord(true);
            JPanel bottom=new JPanel(new BorderLayout(0,5));bottom.add(new JScrollPane(details),BorderLayout.CENTER);bottom.add(controls,BorderLayout.SOUTH);add(bottom,BorderLayout.SOUTH);
            table.getSelectionModel().addListSelectionListener(e->{if(!e.getValueIsAdjusting()&&table.getSelectedRow()>=0){Warning w=warnings.get(table.convertRowIndexToModel(table.getSelectedRow()));details.setText("가져올 내역: "+describe(w.payment)+"\n비교 내역: "+describe(w.compared)+"\n비교 근거: "+w.reason);details.setCaretPosition(0);}});
            if(!warnings.isEmpty())table.setRowSelectionInterval(0,0);
        }
        private static String describe(Payment p){
            StringJoiner items=new StringJoiner(", ");for(model.ReceiptItem item:p.getItems())items.add(item.getItemName()+" × "+item.getQuantity());
            return p.getDateTime()+" | "+p.getMerchant()+" | "+p.getTotalAmount()+"원 | 번호 "+(p.getApprovalNumber().isEmpty()?p.getTransactionId():p.getApprovalNumber())+(items.length()==0?"":" | "+items);
        }
        private void select(boolean selected){for(int i=0;i<model.getRowCount();i++)model.setValueAt(selected,i,0);}
        List<Payment> selected(){boolean[] keep=new boolean[incoming.size()];java.util.Arrays.fill(keep,true);for(int i=0;i<warnings.size();i++)keep[warnings.get(i).index]=Boolean.TRUE.equals(model.getValueAt(i,0));List<Payment> result=new ArrayList<>();for(int i=0;i<incoming.size();i++)if(keep[i])result.add(incoming.get(i));return result;}
    }
    static List<Payment> show(Component parent,List<Payment> incoming,List<Payment> existing,List<Warning> warnings){
        if(warnings.isEmpty())return incoming;
        if(GraphicsEnvironment.isHeadless())return null;
        Form form=new Form(incoming,warnings);
        while(true){
            Object[] buttons={"선택한 내역 가져오기","가져오기 취소"};
            int choice=JOptionPane.showOptionDialog(parent,form,"CSV 중복 의심 "+warnings.size()+"건 확인",JOptionPane.DEFAULT_OPTION,JOptionPane.WARNING_MESSAGE,null,buttons,buttons[1]);
            if(choice!=0)return null;
            List<Payment> selected=form.selected();
            if(!selected.isEmpty())return selected;
            JOptionPane.showMessageDialog(parent,"가져올 내역이 없습니다. 한 건 이상 선택하거나 가져오기를 취소하세요.");
        }
    }
}
