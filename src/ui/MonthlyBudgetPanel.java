package ui;

import java.awt.*;
import java.time.YearMonth;
import java.util.*;
import java.util.List;
import java.util.function.*;
import javax.swing.*;
import javax.swing.event.*;
import javax.swing.table.*;
import model.Payment;
import service.MonthlyBudgetAnalyzer;

/** 월별 총예산 편집과 지출 대비 현황. 예산 미설정과 0원 예산을 구분합니다. */
final class MonthlyBudgetPanel extends JPanel {
    private final JTextField month=new JTextField(YearMonth.now().toString(),9),amount=new JTextField(12);
    private final JButton save=new JButton("예산 저장"),remove=new JButton("예산 해제");
    private final JLabel overview=new JLabel("예산을 설정하세요."),message=new JLabel("월별 전체 지출 예산입니다. 결제금액 기준으로 계산합니다.");
    private final JProgressBar usage=new JProgressBar(0,100);
    private final DefaultTableModel model=new DefaultTableModel(new String[]{"월","예산(원)","사용액(원)","잔액(원)","사용률","상태"},0){
        public boolean isCellEditable(int r,int c){return false;}
        public Class<?> getColumnClass(int c){return c>=1&&c<=3?Long.class:String.class;}
    };
    private final JTable table=new JTable(model);
    private final Supplier<List<Payment>> payments;
    private final Supplier<Map<String,Long>> budgets;
    MonthlyBudgetPanel(Supplier<List<Payment>> payments,Supplier<Map<String,Long>> budgets,BiConsumer<String,Long> onSave,Consumer<String> onRemove){
        super(new BorderLayout(0,12));this.payments=payments;this.budgets=budgets;setName("budgetPage");setOpaque(false);setBorder(BorderFactory.createEmptyBorder(12,12,12,12));
        month.setName("budgetMonth");amount.setName("budgetAmount");save.setName("budgetSaveButton");remove.setName("budgetRemoveButton");
        table.setName("budgetTable");overview.setName("budgetOverview");usage.setName("budgetUsage");message.setName("budgetMessage");
        JPanel top=new JPanel(new GridLayout(0,1,0,10));top.setOpaque(false);
        JPanel inputs=new JPanel(new FlowLayout(FlowLayout.LEFT,8,0));inputs.setOpaque(false);inputs.add(new JLabel("예산 월 YYYY-MM"));inputs.add(month);inputs.add(new JLabel("예산 원"));inputs.add(amount);inputs.add(save);inputs.add(remove);top.add(inputs);
        top.add(overview);usage.setStringPainted(true);top.add(usage);top.add(message);add(top,BorderLayout.NORTH);
        table.setRowHeight(34);table.setFillsViewportHeight(true);table.setAutoCreateRowSorter(true);table.getTableHeader().setReorderingAllowed(false);
        DefaultTableCellRenderer renderer=new DefaultTableCellRenderer(){public Component getTableCellRendererComponent(JTable t,Object v,boolean selected,boolean focus,int row,int col){
            super.getTableCellRendererComponent(t,v,selected,focus,row,col);putClientProperty("html.disable",true);setText(v==null?"미설정":v instanceof Long?money((Long)v):v.toString());setHorizontalAlignment(v instanceof Number?RIGHT:LEFT);setToolTipText(getText());return this;
        }};
        table.setDefaultRenderer(Object.class,renderer);table.setDefaultRenderer(Long.class,renderer);JScrollPane scroll=new JScrollPane(table);scroll.setColumnHeaderView(table.getTableHeader());add(scroll,BorderLayout.CENTER);
        JTextArea hint=new JTextArea("예산을 넘으면 잔액을 음수로 표시하고 알림을 제공합니다. 0원 예산도 설정할 수 있습니다.\n"
            +"내역 추가 또는 예산 변경 시 초과 상태에 진입한 달을 알립니다. 단순 조회·불러오기에는 반복 팝업을 띄우지 않습니다.\n"
            +"표에서 월을 선택하면 해당 예산을 편집할 수 있습니다. 예산 해제는 지출 내역을 삭제하지 않습니다.");
        hint.setEditable(false);hint.setOpaque(false);hint.setLineWrap(true);hint.setWrapStyleWord(true);hint.setRows(3);add(hint,BorderLayout.SOUTH);
        save.addActionListener(e->{try{onSave.accept(validMonth(),MonthlyBudgetAnalyzer.parseAmount(amount.getText()));message.setText("예산 저장 완료 · 자동 저장 대상에 반영했습니다.");}catch(RuntimeException ex){showError(ex);}});
        remove.addActionListener(e->{try{onRemove.accept(validMonth());amount.setText("");message.setText("해당 월 예산을 해제했습니다. 지출 내역은 유지합니다.");}catch(RuntimeException ex){showError(ex);}});
        DocumentListener change=new DocumentListener(){public void insertUpdate(DocumentEvent e){showOverview();}public void removeUpdate(DocumentEvent e){showOverview();}public void changedUpdate(DocumentEvent e){showOverview();}};month.getDocument().addDocumentListener(change);
        table.getSelectionModel().addListSelectionListener(e->{if(!e.getValueIsAdjusting()&&table.getSelectedRow()>=0){String key=table.getValueAt(table.getSelectedRow(),0).toString();month.setText(key);Long value=budgets.get().get(key);amount.setText(value==null?"":value.toString());message.setText("선택한 월의 예산을 편집하거나 해제할 수 있습니다.");}});
        showOverview();
    }
    private String validMonth(){try{String value=month.getText().trim();if(!YearMonth.parse(value).toString().equals(value))throw new IllegalArgumentException();return value;}catch(RuntimeException e){throw new IllegalArgumentException("예산 월은 YYYY-MM 형식으로 입력하세요.");}}
    private void showError(RuntimeException ex){message.setText(ex.getMessage());if(!GraphicsEnvironment.isHeadless())JOptionPane.showMessageDialog(this,ex.getMessage(),"예산 입력 확인",JOptionPane.WARNING_MESSAGE);}
    private void showOverview(){
        try{
            String key=validMonth();MonthlyBudgetAnalyzer.Summary s=MonthlyBudgetAnalyzer.summarize(YearMonth.parse(key),budgets.get().get(key),payments.get());
            overview.setText(key+" · 예산 "+(s.budget==null?"미설정":money(s.budget))+" · 사용 "+money(s.spent)+(s.budget==null?"":" · 잔액 "+money(s.remaining)));
            overview.setForeground(s.isOver()?new Color(180,35,35):new Color(32,39,53));
            usage.setForeground(s.isOver()?new Color(180,35,35):new Color(53,89,220));
            usage.setValue(s.budget==null?0:s.usage==null?(s.isOver()?100:0):s.usage.min(java.math.BigDecimal.valueOf(100)).intValue());usage.setString(s.usageText()+(s.isOver()?" · 예산 초과":""));
        }catch(RuntimeException e){overview.setText("예산 월을 YYYY-MM 형식으로 입력하세요.");usage.setValue(0);usage.setString("월 확인 필요");}
    }
    void refresh(){
        table.clearSelection();model.setRowCount(0);Map<String,Long> totals=MonthlyBudgetAnalyzer.totalsByMonth(payments.get());TreeSet<String> months=new TreeSet<>(budgets.get().keySet());months.add(YearMonth.now().toString());months.addAll(totals.keySet());
        for(String key:months){MonthlyBudgetAnalyzer.Summary s=MonthlyBudgetAnalyzer.summarize(YearMonth.parse(key),budgets.get().get(key),totals.getOrDefault(key,0L));model.addRow(new Object[]{key,s.budget,s.spent,s.budget==null?null:s.remaining,s.usageText(),s.budget==null?"예산 미설정":s.isOver()?"초과":s.remaining==0?"예산 소진":"예산 이내"});}
        showOverview();
    }
    void setEditingEnabled(boolean enabled){month.setEnabled(enabled);amount.setEnabled(enabled);save.setEnabled(enabled);remove.setEnabled(enabled);table.setEnabled(enabled);}
    private static String money(long value){return String.format(Locale.KOREA,"%,d원",value);}
}
