package ui;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.*;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.*;
import java.util.concurrent.ExecutionException;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageReadParam;
import javax.imageio.stream.ImageInputStream;
import model.Payment;
import model.ReceiptItem;
import model.SampleData;
import llm.LocalLlmClient;
import service.SmallPaymentAnalyzer;
import service.MonthlyBudgetAnalyzer;
import service.DuplicatePaymentDetector;
import service.SubscriptionAnalyzer;
import service.ImageReceiptAnalyzer;
import llm.SchoolVisionClient;
import service.DirectImageReceiptAnalyzer;
import service.VisionConnectionCheck;
import service.ReceiptPurchaseAnalyzer;
import storage.AnalysisStore;

/**
 * A·B·C 서비스와 D의 GUI 통합본. JDK 11 이상.
 * 샘플·CSV 읽기·영수증 텍스트 LLM 분석·C의 소액 및 구독 후보 분석을 지원합니다.
 */
public final class MainFrame extends JFrame {
    private static final long serialVersionUID = 1L;
    private static final Color BG = new Color(245,247,251), INK = new Color(32,39,53);
    private static final Color BLUE = new Color(53,89,220), LINE = new Color(226,232,241);

    /** A·B·C가 준비되면 이 접점 안에서 파서 → 매칭 → 분석을 순서대로 호출합니다. */
    @FunctionalInterface
    public interface AnalysisTask {
        AnalysisResult analyze(Path csv, Path receipts, long threshold) throws Exception;
    }
    public static final class AnalysisResult {
        public final List<Payment> payments;
        public final String smallReport, subscriptionReport;
        public final boolean patternAnalysis;
        public final String receiptAnalysisNotes;
        /** B의 매칭 결과에 대응하는 원본 이미지 경로. 기존 3인자 생성자도 유지합니다. */
        public final Map<String,Path> receiptImages;
        public AnalysisResult(List<Payment> payments, String smallReport, String subscriptionReport) {
            this(payments,smallReport,subscriptionReport,Collections.emptyMap());
        }
        public AnalysisResult(List<Payment> payments, String smallReport, String subscriptionReport, Map<String,Path> receiptImages) {
            this(payments,smallReport,subscriptionReport,receiptImages,null);
        }
        public AnalysisResult(List<Payment> payments, String smallReport, String subscriptionReport, Map<String,Path> receiptImages, String receiptAnalysisNotes) {
            this.patternAnalysis=receiptAnalysisNotes!=null;
            this.receiptAnalysisNotes=receiptAnalysisNotes==null?"":receiptAnalysisNotes;
            this.payments = new ArrayList<>(Objects.requireNonNull(payments));
            this.smallReport = Objects.requireNonNull(smallReport);
            this.subscriptionReport = Objects.requireNonNull(subscriptionReport);
            this.receiptImages = Collections.unmodifiableMap(new HashMap<>(Objects.requireNonNull(receiptImages)));
        }
    }

    public MainFrame() { this(null); }
    public MainFrame(AnalysisTask task) {
        super("스마트 지출 관리 · 날짜별 자동저장");
        setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        Workspace workspace = new Workspace(task);
        setContentPane(workspace);
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosing(java.awt.event.WindowEvent e) {
                workspace.requestClose(() -> {dispose();System.exit(0);});
            }
        });
        setMinimumSize(new Dimension(1000,720)); setSize(1320,900); setLocationRelativeTo(null);
    }
    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> { configureUi(); new MainFrame().setVisible(true); });
    }
    static void configureUi() {
        Font font = new Font("Dialog", Font.PLAIN, 13);
        for (Object key : Collections.list(UIManager.getDefaults().keys()))
            if (UIManager.get(key) instanceof Font) UIManager.put(key, font);
    }
    static AnalysisTask sampleTask() {
        return (csv, receipts, threshold) -> {
            return GuiWorkflow.summarize(SampleData.createMatchedPayments(),threshold,Collections.emptyMap(),"");
        };
    }
    @FunctionalInterface
    interface ConnectionCheck { String check() throws Exception; }

    @FunctionalInterface
    interface ImageAnalysisTask {ImageReceiptAnalyzer.Result analyze(Payment payment,Path image)throws Exception;}
    @FunctionalInterface
    interface PurchaseAnalysisTask {ReceiptPurchaseAnalyzer.Draft analyze(Path path)throws Exception;}
    @FunctionalInterface
    interface PurchaseReview {Payment confirm(ReceiptPurchaseAnalyzer.Draft draft,BufferedImage preview,List<Payment> existing);}
    private static final class ImageJob {
        final BufferedImage preview;final ImageReceiptAnalyzer.Result result;
        ImageJob(BufferedImage preview,ImageReceiptAnalyzer.Result result){this.preview=preview;this.result=result;}
    }

    /** JFrame 없이도 화면·이벤트 검사가 가능하도록 분리한 내부 패널입니다. */
    static final class Workspace extends JPanel {
        private static final long serialVersionUID = 1L;
        private final AnalysisTask task;
        private final ConnectionCheck connectionCheck;
        private final JComboBox<String> inputMode=new JComboBox<>(new String[]{"샘플 보기","실제 CSV 읽기","영수증 텍스트 LLM 분석"});
        private final JButton connectionButton=button("텍스트 연결 확인"),visionCheckButton=button("이미지 요청 확인");
        private ConnectionCheck visionCheck=()->VisionConnectionCheck.check(SchoolVisionClient.forImagesFromConfig());
        private final JTextArea modeHint=area(),connectionStatus=area();
        private final JLabel sourceMode=label("샘플 데이터 · 소액·구독 후보 규칙 분석",12);
        private List<Payment> all = new ArrayList<>(), rows = new ArrayList<>();
        private boolean patternAnalysis;
        private String receiptAnalysisNotes="";
        private final JTextField csv = new JTextField("data/payments_3months.csv"), receipts = new JTextField("data/receipts");
        private final JButton chooseCsv = button("CSV 선택"), chooseDir = button("폴더 선택"), run = button("분석 실행"), allButton = button("구매 내역 전체 보기");
        private final JComboBox<String> month = new JComboBox<>(new String[] {"전체 기간"});
        private final JSpinner threshold = new JSpinner(new SpinnerNumberModel(10000,0,1000000,1000));
        private final JLabel status = label("대기 중 · 분석 실행을 누르면 팀 샘플 데이터를 표시합니다.",12);
        private final JLabel total = label("0원",26), small = label("0원",24), matched = label("매칭 0건",12);
        private final Pie pie = new Pie();
        private final JLabel subscriptionValue=label("분석 전",22);
        private final DefaultTableModel payments = model("결제번호","결제 일시","가맹점","금액","매칭 여부");
        private final DefaultTableModel items = model("품목명","단가","수량","카테고리","합계");
        private final JTable paymentTable = table(payments), itemTable = table(items);
        private final DefaultTableModel recent = model("결제 일시","가맹점","구매 품목","금액","매칭 여부");
        private final JTable recentTable = table(recent);
        private final JLabel recentTitle = label("최근 구매 · 분석 실행 후 표시",15);
        private boolean updatingRecent;
        private final JTextArea smallReport = area(), subReport = area();
        private final CardLayout cards = new CardLayout();
        private final JPanel pages = new JPanel(cards);
        private final JLabel itemTitle = label("결제를 선택하면 품목이 표시됩니다",14);
        private final JLabel pageTitle = label("지출 요약",22);
        private final JPanel filters = new JPanel(new FlowLayout(FlowLayout.RIGHT,8,0));
        private final JMenu importMenu = new JMenu("불러오기 ▾");
        private final JMenuItem importShortcut = new JMenuItem("CSV 지출 내역 가져오기…");
        private final JButton saveAnalysis = button("가계부 저장");
        private final JMenuItem loadAnalysis = new JMenuItem("저장한 가계부 열기…"), loadRecent = new JMenuItem("최신 자동 저장본 열기");
        private final JButton clearData = button("현재 데이터 비우기");
        private AnalysisStore analysisStore = new AnalysisStore();
        private boolean analysisBusy,storageBusy,pendingSave,pendingHistory,unsavedChanges;
        private AnalysisStore.Snapshot restoredSnapshot;
        void configureAnalysisStore(AnalysisStore store){if(busy)throw new IllegalStateException("작업 중입니다.");analysisStore=Objects.requireNonNull(store);}
        @FunctionalInterface interface StorageTask<T>{T run()throws Exception;}
        private Path activeHistoryFile; // 현재 실행에서 수정할 자동 저장 파일
        private boolean restoringAnalysis;
        private final Map<String,JButton> navButtons = new LinkedHashMap<>();
        private boolean updating, busy, refreshing;
        private final java.util.function.Supplier<llm.LlmClient> llmFactory;
        private final ImageAnalysisTask imageTask;
        private final JButton addPurchase=button("영수증 사진으로 새 구매 추가");
        private final JButton manualButton=button("지출 직접 입력"),newSheetButton=button("새 가계부");
        private final DefaultTableModel smallSummary = model("소액 기준(원)","전체 건수","소액 건수","소액 합계(원)","전체 지출 대비(%)");
        private final DefaultTableModel smallMerchants = model("가맹점","소액 건수","소액 합계(원)");
        private final DefaultTableModel subscriptionRows = model("가맹점","반복 주기","평균 금액(원)","확인 횟수","마지막 결제일","다음 예상 결제일");
        private final JTable smallSummaryTable=table(smallSummary), smallMerchantTable=table(smallMerchants), subscriptionTable=table(subscriptionRows);
        private final JLabel smallTableNote=label("등록 내역이 없습니다.",12), subscriptionTableNote=label("등록 내역이 없습니다.",12);
        private final Map<String,Long> monthlyBudgets=new TreeMap<>();
        private final Set<String> warnedBudgetMonths=new HashSet<>();
        private java.util.function.Consumer<String> budgetAlert=message->{if(!GraphicsEnvironment.isHeadless())JOptionPane.showMessageDialog(this,message,"월별 예산 초과 알림",JOptionPane.WARNING_MESSAGE);};
        void configureBudgetAlert(java.util.function.Consumer<String> alert){budgetAlert=Objects.requireNonNull(alert);}
        private final JLabel budgetStatus=label("이번 달 예산 미설정 · 예산 관리에서 설정하세요.",12);
        private final MonthlyBudgetPanel budgetPanel=new MonthlyBudgetPanel(()->all,()->monthlyBudgets,this::setMonthlyBudget,this::removeMonthlyBudget);
        @FunctionalInterface interface DuplicateReview {List<Payment> review(List<Payment> incoming,List<Payment> existing,List<DuplicatePaymentDetector.Warning> warnings);}
        private DuplicateReview duplicateReview=(incoming,existing,warnings)->DuplicateImportReview.show(this,incoming,existing,warnings);
        void configureDuplicateReview(DuplicateReview review){duplicateReview=Objects.requireNonNull(review);}
        private static final class ImportCancelledException extends IOException {ImportCancelledException(){super("CSV 가져오기를 취소했습니다.");}}
        private String sheetName="기본 가계부";
        private final JLabel sheetLabel=label("현재 가계부 · 기본 가계부",12);
        @FunctionalInterface interface ManualInput {Payment read(java.util.List<Payment> existing);}
        private ManualInput manualInput=existing->ManualExpenseForm.show(this,existing);
        void configureManualInput(ManualInput input){manualInput=Objects.requireNonNull(input);}
        private PurchaseAnalysisTask purchaseTask=path->new ReceiptPurchaseAnalyzer(SchoolVisionClient.forImagesFromConfig()).analyze(path);
        private PurchaseReview purchaseReview=(draft,preview,existing)->ReceiptPurchaseReview.show(this,draft,preview,existing);
        private final Map<String,ImageReceiptAnalyzer.Result> imageResults=new HashMap<>();
        private final JCheckBox autoOcr=new JCheckBox("사진 연결 시 품목 자동 분석",true);
        private final JButton retryOcr=button("사진 다시 분석"),ocrTextButton=button("모델 응답 보기");
        private final Map<String,Path> receiptImages = new HashMap<>();
        private final Map<String,BufferedImage> previewCache = new HashMap<>();
        private final Map<String,String> previewErrors = new HashMap<>();
        private final Set<String> loadingImages = new HashSet<>();
        private int receiptRevision;
        private final ReceiptView receiptView = new ReceiptView();
        private final JButton imageButton = button("이미지 연결"), zoomButton = button("확대 보기"), clearImage = button("연결 해제");
        private final JTextArea imageState = area();

        Workspace(AnalysisTask task) {
            this(task,()->LocalLlmClient.forSunmoonLlmFromConfig().ask("짧은 한국어 인사로 답하세요.","연결 확인용 인사입니다. 안녕하세요."));
        }
        Workspace(AnalysisTask task,ConnectionCheck connectionCheck) {
            this(task,connectionCheck,LocalLlmClient::forSunmoonLlmFromConfig);
        }
        Workspace(AnalysisTask task,ConnectionCheck connectionCheck,java.util.function.Supplier<llm.LlmClient> llmFactory) {
            this(task,connectionCheck,llmFactory,null);
        }
        Workspace(AnalysisTask task,ConnectionCheck connectionCheck,java.util.function.Supplier<llm.LlmClient> llmFactory,ImageAnalysisTask imageTask) {
            super(new BorderLayout(0,0));this.task=task;this.connectionCheck=Objects.requireNonNull(connectionCheck);this.llmFactory=Objects.requireNonNull(llmFactory);
            this.imageTask=imageTask!=null?imageTask:(payment,path)->new DirectImageReceiptAnalyzer(SchoolVisionClient.forImagesFromConfig()).analyze(payment,path);setBackground(BG);
            inputMode.setName("inputMode");visionCheckButton.setName("visionCheckButton");connectionButton.setName("connectionButton");connectionStatus.setName("connectionStatus");
            inputMode.setEnabled(task==null);
            csv.setName("csvPath"); receipts.setName("receiptDir"); run.setName("runButton");
            month.setName("monthBox"); threshold.setName("threshold"); status.setName("statusLabel");
            paymentTable.setName("paymentTable"); itemTable.setName("itemTable");
            recentTable.setName("recentTable"); allButton.setName("viewAllButton");
            smallReport.setName("smallReport"); subReport.setName("subscriptionReport");
            subscriptionValue.setName("subscriptionValue");total.setName("totalValue"); small.setName("smallValue"); pie.setName("categoryPie");
            autoOcr.setName("autoOcr");retryOcr.setName("retryOcr");ocrTextButton.setName("ocrTextButton");autoOcr.setOpaque(false);
            imageButton.setName("imageButton");zoomButton.setName("zoomButton");clearImage.setName("clearImageButton");clearImage.setToolTipText("사진·추출 품목 연결 해제 (직접 입력 품목·결제금액 보존)");
            manualButton.setName("manualInputButton");newSheetButton.setName("newSheetButton");sheetLabel.setName("sheetNameLabel");
            manualButton.addActionListener(e->chooseManualExpense());newSheetButton.addActionListener(e->chooseNewSheet());
            addPurchase.setName("addPurchaseButton");addPurchase.setToolTipText("영수증 사진을 학교 LLM에 전송하고 확인 후 새 결제를 추가합니다.");
            addPurchase.addActionListener(e->chooseNewPurchase());
            imageState.setName("imageState");receiptView.setName("receiptPreview");
            add(header(),BorderLayout.NORTH); add(sidebar(),BorderLayout.WEST);
            JPanel content = new JPanel(new BorderLayout(0,12)); content.setOpaque(false);
            content.setBorder(BorderFactory.createEmptyBorder(16,18,14,18));
            content.add(toolbar(),BorderLayout.NORTH);
            pages.setOpaque(false); pages.add(dashboard(),"home"); pages.add(history(),"history"); pages.add(reports(),"reports");pages.add(importPage(),"import");pages.add(budgetPanel,"budget");
            content.add(pages,BorderLayout.CENTER); content.add(status,BorderLayout.SOUTH); add(content,BorderLayout.CENTER);
            run.addActionListener(e -> analyze());
            chooseCsv.addActionListener(e -> choose(false)); chooseDir.addActionListener(e -> choose(true));
            month.addActionListener(e -> { if (!updating && !restoringAnalysis) {refresh();autoSave();} });
            threshold.addChangeListener(e -> { if (!busy && !restoringAnalysis) {refresh();autoSave();} });
            paymentTable.getSelectionModel().addListSelectionListener(e -> { if (!refreshing&&!e.getValueIsAdjusting()) selectPayment(); });
            allButton.addActionListener(e -> showPage("history"));
            importShortcut.addActionListener(e -> showPage("import"));
            saveAnalysis.addActionListener(e -> chooseSaveAnalysis());
            loadAnalysis.addActionListener(e -> chooseLoadAnalysis());
            loadRecent.addActionListener(e -> loadLatestAnalysis());
            clearData.setName("clearDataButton");
            clearData.setToolTipText("현재 화면의 데이터만 비웁니다. 저장된 .sems 파일과 원본 CSV·영수증은 유지됩니다.");
            clearData.addActionListener(e -> clearCurrentData());
            inputMode.addActionListener(e->updateModeHint());connectionButton.addActionListener(e->checkConnection());visionCheckButton.addActionListener(e->checkVisionConnection());
            imageButton.addActionListener(e -> chooseImage());zoomButton.addActionListener(e -> zoomImage());
            retryOcr.addActionListener(e->{Payment p=selectedPayment();if(p!=null&&receiptImages.containsKey(p.getTransactionId()))analyzeImage(p.getTransactionId(),receiptImages.get(p.getTransactionId()));});
            ocrTextButton.addActionListener(e->{Payment p=selectedPayment();if(p==null)return;
                ImageReceiptAnalyzer.Result result=imageResults.get(p.getTransactionId());if(result==null||GraphicsEnvironment.isHeadless())return;
                JTextArea text=new JTextArea(result.text,24,55);text.setEditable(false);text.setLineWrap(true);text.setWrapStyleWord(true);
                JOptionPane.showMessageDialog(this,new JScrollPane(text),"이미지 분석 모델의 응답 · 원본과 비교하세요",JOptionPane.INFORMATION_MESSAGE);
            });
            clearImage.addActionListener(e -> {
                Payment p=selectedPayment();if(p==null)return;
                String id=p.getTransactionId();
                receiptImages.remove(id);previewCache.remove(id);previewErrors.remove(id);imageResults.remove(id);
                p.detachItems();
                refresh();
                autoSave();
                // 표가 정렬되어 있어도 연결을 해제한 결제를 계속 선택합니다.
                for(int i=0;i<paymentTable.getRowCount();i++)if(id.equals(paymentTable.getValueAt(i,0))){paymentTable.setRowSelectionInterval(i,i);break;}
                showReceipt(p);status.setText(p.isManualEntry()?"연결 해제 완료 · 직접 입력한 상품과 결제금액은 유지하고 영수증 확인 상태를 초기화했습니다.":"연결 해제 완료 · 선택 결제의 사진·품목·모델 응답을 초기화했습니다. 결제금액과 구매 건수는 유지됩니다.");
            });
            recentTable.getSelectionModel().addListSelectionListener(e -> {
                if(!updatingRecent&&!e.getValueIsAdjusting())openRecent();
            });
            status.setText("분석 결과는 날짜별로 자동 저장됩니다. 저장된 결과는 저장한 가계부 열기로 열 수 있습니다.");
            inspectSavedAnalyses();
            recentTitle.setText("최근 구매 · 데이터를 불러오면 표시됩니다");updateModeHint();showReceipt(null);showPage("home");
        }
        private JPanel header() {
            JPanel p = white(new BorderLayout()); p.setBorder(BorderFactory.createEmptyBorder(17,22,17,22));
            JPanel heading=new JPanel(new GridLayout(0,1,0,4));heading.setOpaque(false);
            heading.add(label("스마트 지출 관리",21));heading.add(sheetLabel);p.add(heading,BorderLayout.WEST);
            sourceMode.setForeground(BLUE);p.add(sourceMode,BorderLayout.EAST);return p;
        }
        private JPanel sidebar() {
            JPanel p = white(null); p.setLayout(new BoxLayout(p,BoxLayout.Y_AXIS));
            p.setPreferredSize(new Dimension(220,0)); p.setBorder(BorderFactory.createEmptyBorder(22,12,12,12));
            String[] labels = {"메인","구매 내역","분석 결과","예산 관리"}, names = {"home","history","reports","budget"};
            for (int i=0;i<labels.length;i++) {
                JButton b = button(labels[i]); String page = names[i]; b.setName("nav-"+page);
                b.setPreferredSize(new Dimension(196,40)); b.setMaximumSize(new Dimension(196,40)); b.setAlignmentX(LEFT_ALIGNMENT);
                b.addActionListener(e -> showPage(page));navButtons.put(page,b);p.add(b);p.add(Box.createVerticalStrut(10));
            }
            p.add(Box.createVerticalStrut(12));
            clearData.setPreferredSize(new Dimension(196,40));clearData.setMaximumSize(new Dimension(196,40));clearData.setAlignmentX(LEFT_ALIGNMENT);
            p.add(clearData);
            p.add(Box.createVerticalGlue()); p.add(label("팀원 D · Java Swing",11)); return p;
        }
        private JPanel toolbar(){
            JPanel p=new JPanel(new BorderLayout(12,8));p.setOpaque(false);
            JPanel heading=new JPanel(new BorderLayout(12,0));heading.setOpaque(false);heading.add(pageTitle,BorderLayout.WEST);
            filters.setOpaque(false);filters.add(label("조회 월",12));filters.add(month);heading.add(filters,BorderLayout.EAST);
            JPanel actions=new JPanel(new GridLayout(0,1,0,6));actions.setOpaque(false);
            JPanel entryActions=new JPanel(new FlowLayout(FlowLayout.RIGHT,8,0)),fileActions=new JPanel(new FlowLayout(FlowLayout.RIGHT,8,0));
            entryActions.setOpaque(false);fileActions.setOpaque(false);
            importShortcut.setName("importShortcut");saveAnalysis.setName("saveAnalysisButton");loadAnalysis.setName("loadAnalysisButton");
            entryActions.add(newSheetButton);entryActions.add(manualButton);entryActions.add(addPurchase);
            JMenuBar fileMenu=new JMenuBar();fileMenu.setOpaque(false);fileMenu.setBorder(BorderFactory.createEmptyBorder());
            importMenu.setName("importMenu");importMenu.setFont(saveAnalysis.getFont());
            importMenu.add(loadAnalysis);importMenu.add(loadRecent);importMenu.addSeparator();importMenu.add(importShortcut);
            fileMenu.add(importMenu);fileActions.add(saveAnalysis);fileActions.add(fileMenu);actions.add(entryActions);actions.add(fileActions);
            loadRecent.setName("loadRecentButton");
            saveAnalysis.setToolTipText("현재 가계부·분석 결과·연결 사진을 .sems로 저장합니다.");
            p.add(heading,BorderLayout.NORTH);p.add(actions,BorderLayout.CENTER);return p;
        }
        private JPanel importPage(){
            JPanel outer=new JPanel(new BorderLayout());outer.setOpaque(false);outer.setName("importPage");
            JPanel form=white(new BorderLayout(0,16));form.setBorder(BorderFactory.createEmptyBorder(22,22,22,22));
            JPanel intro=white(new GridLayout(0,1,0,10));intro.add(label("결제 내역과 영수증을 준비하세요",18));
            intro.add(label("사진 없이 시작하려면 상단 지출 직접 입력을, 새 가계부를 시작하려면 상단 새 가계부를 사용하세요.",13));
            modeHint.setBorder(BorderFactory.createEmptyBorder());modeHint.setRows(2);modeHint.setFont(new Font("Dialog",Font.PLAIN,12));intro.add(modeHint);
            form.add(intro,BorderLayout.NORTH);form.add(fileBar(),BorderLayout.CENTER);
            JTextArea hint=area();hint.setText("분석이 끝나면 메인 화면에 지출 요약과 최근 구매가 표시됩니다.\n"
                +"지출 직접 입력은 사진·API 없이 상품을 하나씩 등록합니다. 새 시트는 이름을 정하고 빈 가계부로 시작합니다.\n"
                +"사진으로 새 구매를 추가할 때는 추출값을 확인 후 등록합니다.\n"
                +"LLM 분석 모드는 결제번호.txt의 내용을 학교 서버에 전송합니다. 이 모드는 TXT를 사용합니다. 사진은 구매 내역에서 자동 분석을 켜고 연결하세요.\n"
                +"구매 내역에서는 결제를 선택해 PNG/JPG 영수증을 연결할 수 있습니다. 사진 자동 분석은 사진을 학교 서버에 직접 보냅니다. 이미지 지원 모델과 API 키가 필요합니다.\n"
                +"분석할 때마다 .smart-expense 폴더에 '분석_날짜_시간.sems' 파일을 새로 만듭니다. 같은 분에 반복 분석하면 _2, _3이 붙습니다. 상단 '불러오기' 메뉴에서 '저장한 가계부 열기' 또는 '최신 자동 저장본 열기'를 이용하세요. 저장 파일에는 영수증 사진과 결제 정보가 포함되므로 안전하게 보관하세요.\n"
                +"왼쪽 '현재 데이터 비우기'는 화면의 결과와 입력 경로만 초기화하며 .sems 저장 파일 및 원본 CSV·영수증은 삭제하지 않습니다.");
            JPanel bottom=white(new BorderLayout(0,6));bottom.add(hint,BorderLayout.NORTH);
            JPanel llmPanel=white(new BorderLayout(8,0));JPanel checks=white(new GridLayout(0,1,0,5));checks.add(connectionButton);checks.add(visionCheckButton);llmPanel.add(checks,BorderLayout.WEST);
            connectionStatus.setText("텍스트 확인은 인사만, 이미지 확인은 숫자 테스트 그림만 보냅니다.\n실제 영수증 사진은 구매 내역의 자동 분석에서 학교 서버로 전송됩니다.");
            connectionStatus.setRows(3);connectionStatus.setFont(new Font("Dialog",Font.PLAIN,12));llmPanel.add(connectionStatus,BorderLayout.CENTER);
            bottom.add(llmPanel,BorderLayout.SOUTH);
            JPanel restorePanel=white(new FlowLayout(FlowLayout.LEFT,8,0));
            
            restorePanel.add(label("자동 저장 폴더: " + AnalysisStore.analysisDirectory(),11));
            bottom.add(restorePanel,BorderLayout.CENTER);
            form.add(bottom,BorderLayout.SOUTH);outer.add(form,BorderLayout.NORTH);return outer;
        }
        private void showPage(String page){
            cards.show(pages,page);
            pageTitle.setText(page.equals("home")?"지출 요약":page.equals("history")?"구매 내역":page.equals("reports")?"분석 결과":page.equals("budget")?"월별 예산 관리":"데이터 불러오기");
            filters.setVisible(page.equals("home")||page.equals("history"));
            for(Map.Entry<String,JButton> entry:navButtons.entrySet())entry.getValue().setBackground(entry.getKey().equals(page)?new Color(237,241,255):Color.WHITE);
            revalidate();repaint();
        }
        private JPanel fileBar() {
            JPanel p = white(new GridBagLayout()); p.setBorder(BorderFactory.createEmptyBorder(12,14,12,14));
            GridBagConstraints c = new GridBagConstraints(); c.fill=GridBagConstraints.HORIZONTAL;
            c.insets=new Insets(3,4,3,4);
            c.gridy=0; c.gridx=0; p.add(label("결제 CSV",12),c); c.gridx=1;c.weightx=1;p.add(csv,c);c.gridx=2;c.weightx=0;p.add(chooseCsv,c);
            c.gridy=1;c.gridx=0;p.add(label("영수증 폴더",12),c);c.gridx=1;c.weightx=1;p.add(receipts,c);c.gridx=2;c.weightx=0;p.add(chooseDir,c);
            JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT,8,0)); actions.setOpaque(false);
            actions.add(inputMode);actions.add(label("소액 기준",12));threshold.setPreferredSize(new Dimension(105,30));actions.add(threshold);actions.add(label("원 이하",12));actions.add(run);
            c.gridy=2;c.gridx=0;c.gridwidth=3;p.add(actions,c);
            return p;
        }
        private void updateModeHint(){
            int mode=inputMode.getSelectedIndex();
            modeHint.setText(mode==0?"샘플 보기: 파일 선택 없이 팀 샘플 결제 9건과 기존 품목을 표시합니다. API 키가 필요 없습니다.":
                mode==1?"실제 CSV 읽기: 결제 목록과 금액만 읽습니다. API 키가 필요 없고 품목 추출은 하지 않습니다.":
                "LLM 분석: 선택 폴더의 결제번호.txt 내용을 학교 LLM 서버에 보내 품목·카테고리를 추출합니다. .env 키가 필요하며 PNG/JPG 사진은 전송하지 않습니다.");
        }
        private void checkConnection(){
            if(busy)return;setBusy(true);connectionStatus.setText("LLM 연결을 확인하고 있습니다...");
            new SwingWorker<String,Void>(){
                @Override protected String doInBackground()throws Exception{return connectionCheck.check();}
                @Override protected void done(){
                    try{
                        String answer=get();if(answer==null||answer.trim().isEmpty())throw new IllegalStateException("서버가 빈 답변을 반환했습니다.");
                        String preview=answer.trim();if(preview.length()>120)preview=preview.substring(0,120)+"…";
                        connectionStatus.setText("연결 성공 · 서버 답변: "+preview+"\n이 확인은 영수증 분석이나 매칭을 수행하지 않습니다.");
                        status.setText("LLM 연결 확인 완료 · 결제·이미지 전송 없음");
                    }catch(InterruptedException e){Thread.currentThread().interrupt();connectionStatus.setText("연결 확인이 중단되었습니다.");}
                    catch(ExecutionException e){connectionStatus.setText("연결 확인 실패: "+safeMessage(e.getCause()));status.setText("LLM 연결 실패 · .env/환경변수와 네트워크를 확인하세요.");}
                    catch(RuntimeException e){connectionStatus.setText("연결 확인 실패: "+safeMessage(e));}
                    finally{setBusy(false);}
                }
            }.execute();
        }
        // 테스트에서는 실제 학교 서버 대신 확인 작업을 주입할 수 있습니다.
        void setVisionCheck(ConnectionCheck check){this.visionCheck=Objects.requireNonNull(check);}
        private void checkVisionConnection(){
            if(busy)return;setBusy(true);connectionStatus.setText("숫자 테스트 그림으로 이미지 요청을 확인하고 있습니다...");
            new SwingWorker<String,Void>(){
                @Override protected String doInBackground()throws Exception{return visionCheck.check();}
                @Override protected void done(){
                    try{String result=get();connectionStatus.setText(result);status.setText(result);}
                    catch(InterruptedException e){Thread.currentThread().interrupt();connectionStatus.setText("이미지 확인이 중단되었습니다.");}
                    catch(ExecutionException e){connectionStatus.setText("이미지 요청 확인 실패: "+safeMessage(e.getCause()));status.setText("이미지 지원 여부를 확인하지 못했습니다. 설정과 오류 안내를 확인하세요.");}
                    finally{setBusy(false);}
                }
            }.execute();
        }
        private JPanel dashboard() {
            JPanel p = new JPanel(new BorderLayout(0,14));p.setOpaque(false);p.setName("homePage");
            JPanel metrics = new JPanel(new GridLayout(1,4,10,0));metrics.setOpaque(false);
            metrics.add(stat("선택 기간 총지출",total,matched));
            metrics.add(stat("소액 지출",small,label("데이터 불러오기에서 기준 설정",11)));
            metrics.add(stat("정기 구독 후보",subscriptionValue,label("불러온 전체 기간 기준 · 확정 아님",11)));
            JPanel chart = white(new BorderLayout());chart.add(label("등록 품목 카테고리",13),BorderLayout.NORTH);chart.add(pie,BorderLayout.CENTER);
            chart.setBorder(BorderFactory.createEmptyBorder(14,10,10,10));metrics.add(chart);metrics.setPreferredSize(new Dimension(0,235));p.add(metrics,BorderLayout.NORTH);
            JPanel list=white(new BorderLayout(0,8));
            JPanel heading=white(new BorderLayout(8,0));heading.setBorder(BorderFactory.createEmptyBorder(10,12,3,12));
            heading.add(recentTitle,BorderLayout.WEST);heading.add(allButton,BorderLayout.EAST);list.add(heading,BorderLayout.NORTH);
            recentTable.getColumnModel().getColumn(2).setPreferredWidth(300);list.add(scroll(recentTable),BorderLayout.CENTER);
            JLabel hint=label("선택한 기간의 최근 결제 최대 5건입니다. 행을 선택하면 구매 내역의 해당 결제로 이동합니다.",12);
            hint.setBorder(BorderFactory.createEmptyBorder(6,12,10,12));list.add(hint,BorderLayout.SOUTH);p.add(list,BorderLayout.CENTER);
            JPanel notes=new JPanel(new GridLayout(0,1,0,6));notes.setOpaque(false);budgetStatus.setName("budgetStatus");notes.add(budgetStatus);
            notes.add(label("원형 도표는 직접 입력한 품목과 연결된 영수증 품목을 집계합니다. 품목 없는 결제는 제외됩니다.",11));p.add(notes,BorderLayout.SOUTH);return p;
        }
        private JPanel history() {
            JPanel p=new JPanel(new BorderLayout());p.setOpaque(false);p.setName("historyPage");
            JPanel upper=white(new BorderLayout(0,8));upper.add(label("결제 목록",15),BorderLayout.NORTH);upper.add(scroll(paymentTable),BorderLayout.CENTER);
            JPanel lower=white(new BorderLayout(0,8));lower.add(itemTitle,BorderLayout.NORTH);lower.add(scroll(itemTable),BorderLayout.CENTER);
            JPanel original=white(new BorderLayout(0,6));original.setBorder(BorderFactory.createEmptyBorder(6,8,6,8));
            JPanel controls=white(new FlowLayout(FlowLayout.LEFT,5,0));controls.add(imageButton);controls.add(zoomButton);controls.add(clearImage);
            JPanel photoActions=white(new GridLayout(0,1,0,5));photoActions.add(controls);
            JPanel recognition=white(new FlowLayout(FlowLayout.LEFT,5,0));recognition.add(autoOcr);recognition.add(retryOcr);photoActions.add(recognition);
            JPanel inspect=white(new FlowLayout(FlowLayout.LEFT,5,0));inspect.add(ocrTextButton);inspect.add(label("영수증 사진을 학교 LLM에 전송",11));photoActions.add(inspect);
            original.add(photoActions,BorderLayout.NORTH);original.add(receiptView,BorderLayout.CENTER);
            imageState.setFont(new Font("Dialog",Font.PLAIN,11));imageState.setBorder(BorderFactory.createEmptyBorder(4,4,4,4));imageState.setRows(3);
            JScrollPane stateScroll=new JScrollPane(imageState);stateScroll.setBorder(BorderFactory.createEmptyBorder());stateScroll.setPreferredSize(new Dimension(0,88));
            original.add(stateScroll,BorderLayout.SOUTH);
            JSplitPane comparison=new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,original,lower);comparison.setResizeWeight(.38);comparison.setDividerSize(9);
            original.setMinimumSize(new Dimension(270,220));lower.setMinimumSize(new Dimension(300,220));
            JSplitPane split=new JSplitPane(JSplitPane.VERTICAL_SPLIT,upper,comparison);split.setResizeWeight(.38);split.setDividerSize(9);
            upper.setMinimumSize(new Dimension(0,130));comparison.setMinimumSize(new Dimension(0,240));p.add(split);return p;
        }

        private Payment selectedPayment(){
            int selected=paymentTable.getSelectedRow();if(selected<0)return null;
            int index=paymentTable.convertRowIndexToModel(selected);return index<rows.size()?rows.get(index):null;
        }
        private void chooseManualExpense(){
            if(busy)return;
            try{Payment entered=manualInput.read(Collections.unmodifiableList(new ArrayList<>(all)));if(entered!=null)addManualExpense(entered);}
            catch(RuntimeException e){error("직접 입력 실패: "+safeMessage(e));}
        }
        void addManualExpense(Payment entered){
            if(busy)return;
            if(entered==null||!entered.isManualEntry()||entered.isMatched())throw new IllegalArgumentException("영수증 미확인 직접 입력 내역이 필요합니다.");
            List<Payment> combined=new ArrayList<>(all);combined.add(entered);
            AnalysisStore.Snapshot candidate=new AnalysisStore.Snapshot(combined,receiptImages,imageResults,
                sourceMode.getText(),csv.getText(),receipts.getText(),"전체 기간",smallReport.getText(),subReport.getText(),receiptAnalysisNotes,
                ((Number)threshold.getValue()).longValue(),inputMode.getSelectedIndex(),true,sheetName,monthlyBudgets);
            try{AnalysisStore.validate(candidate);}catch(IOException e){throw new IllegalArgumentException(e.getMessage(),e);}
            all=combined;patternAnalysis=true;
            updating=true;
            try{
                TreeSet<String> months=new TreeSet<>();for(Payment payment:all)months.add(YearMonth.from(payment.getDateTime()).toString());
                month.removeAllItems();month.addItem("전체 기간");for(String m:months)month.addItem(m);month.setSelectedItem("전체 기간");
            }finally{updating=false;}
            refresh();selectPaymentById(entered.getTransactionId());showPage("home");
            sourceMode.setText("직접 입력 · 소액·구독 후보 규칙 분석");
            status.setText("직접 입력 등록 완료 · "+entered.getItems().get(0).getItemName()+" · "+money(entered.getTotalAmount())+" · 영수증 미확인");
            notifyBudgetExceeded();autoSave();
        }
        private void chooseNewSheet(){
            if(busy||GraphicsEnvironment.isHeadless())return;
            String name=JOptionPane.showInputDialog(this,"새 가계부 시트의 이름을 입력하세요. 현재 내역은 먼저 저장합니다.","새 가계부",JOptionPane.QUESTION_MESSAGE);
            if(name==null)return;
            try{createSheet(name.trim());}catch(RuntimeException e){error("새 시트 생성 실패: "+safeMessage(e));}
        }
        private static final class CreatedSheet {
            final AnalysisStore.Snapshot data;final Path path;
            CreatedSheet(AnalysisStore.Snapshot data,Path path){this.data=data;this.path=path;}
        }
        void createSheet(String name){
            if(busy)return;
            try{AnalysisStore.validateSheetName(name);}catch(IOException e){throw new IllegalArgumentException(e.getMessage(),e);}
            final AnalysisStore.Snapshot previous=snapshot();final Path previousFile=activeHistoryFile;final boolean previousDirty=unsavedChanges;
            final AnalysisStore.Snapshot empty=new AnalysisStore.Snapshot(Collections.emptyList(),Collections.emptyMap(),Collections.emptyMap(),
                "새 가계부 · 직접 입력 가능","","","전체 기간","직접 입력 또는 분석 후 소액 통계를 확인하세요.",
                "내역이 쌓이면 구독 후보를 분석합니다.","",10000,1,true,name);
            status.setText("현재 내역을 보관하고 새 시트를 만드는 중입니다...");
            runStorage(()->{
                if(!previous.payments.isEmpty()||!previous.monthlyBudgets.isEmpty()||previousDirty){
                    if(previousFile==null)analysisStore.saveHistory(previous);else analysisStore.save(previousFile,previous);
                }
                return new CreatedSheet(empty,analysisStore.saveHistory(empty));
            },created->{
                restoringAnalysis=true;
                try{
                    applySnapshot(created.data);releaseRestoredImages();activeHistoryFile=created.path;
                    pendingSave=false;pendingHistory=false;unsavedChanges=false;
                    status.setText("새 시트 생성 완료 · "+sheetName+" · 지출 직접 입력으로 시작하세요. 이전 시트는 저장한 가계부 열기로 열 수 있습니다.");
                }catch(RuntimeException e){
                    applySnapshot(previous);activeHistoryFile=previousFile;
                    new SwingWorker<Void,Void>(){@Override protected Void doInBackground()throws Exception{Files.deleteIfExists(created.path);return null;}}.execute();
                    error("새 시트 화면 반영 실패: "+safeMessage(e)+" · 기존 내역을 복구했습니다.");
                }finally{restoringAnalysis=false;}
            },e->{unsavedChanges=true;error("새 시트 생성 실패: "+safeMessage(e)+" · 기존 내역은 유지됩니다.");});
        }
        private void chooseNewPurchase(){
            if(busy)return;
            JFileChooser chooser=new JFileChooser();chooser.setDialogTitle("새 구매로 추가할 영수증 사진 · 학교 LLM에 전송");
            chooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("영수증 PNG / JPG / JPEG","png","jpg","jpeg"));
            if(chooser.showOpenDialog(this)==JFileChooser.APPROVE_OPTION)addPurchaseFromImage(chooser.getSelectedFile().toPath());
        }
        // 테스트에서는 실제 학교 호출과 확인 창을 각각 대체합니다. 기본 경로는 동일한 학교 이미지 클라이언트입니다.
        void configurePurchaseFlow(PurchaseAnalysisTask task,PurchaseReview review){purchaseTask=Objects.requireNonNull(task);purchaseReview=Objects.requireNonNull(review);}
        void addPurchaseFromImage(Path path){
            if(busy)return;
            final int revision=receiptRevision;
            setBusy(true);status.setText("새 구매 영수증을 학교 LLM으로 분석 중 · 완료 후 내용을 확인하세요...");
            new SwingWorker<ReceiptPurchaseAnalyzer.Draft,Void>(){
                private BufferedImage preview;
                @Override protected ReceiptPurchaseAnalyzer.Draft doInBackground()throws Exception{
                    preview=readReceiptImage(path);return Objects.requireNonNull(purchaseTask.analyze(path));
                }
                @Override protected void done(){
                    try{
                        ReceiptPurchaseAnalyzer.Draft draft=get();if(revision!=receiptRevision)return;
                        Payment payment=purchaseReview.confirm(draft,preview,Collections.unmodifiableList(new ArrayList<>(all)));
                        if(payment==null){status.setText("새 구매 추가를 취소했습니다. 구매 내역은 유지됩니다.");return;}
                        // 집계에 사용할 전체 금액과 품목을 먼저 검증합니다. 실패 시 기존 목록을 변경하지 않습니다.
                        List<Payment> combined=new ArrayList<>(all);combined.add(payment);
                        long paymentsTotal=0,itemsTotal=0;
                        for(Payment p:combined){
                            paymentsTotal=Math.addExact(paymentsTotal,p.getTotalAmount());
                            if(p.isMatched()||p.isManualEntry())for(ReceiptItem item:p.getItems())itemsTotal=Math.addExact(itemsTotal,item.getAmount());
                        }
                        ImageReceiptAnalyzer.Result result=new ImageReceiptAnalyzer.Result(draft.response,payment.getItems());
                        GuiWorkflow.summarize(combined,((Number)threshold.getValue()).longValue(),receiptImages,"");
                        all=combined;String id=payment.getTransactionId();
                        receiptImages.put(id,path);previewCache.put(id,preview);imageResults.put(id,result);
                        patternAnalysis=true;
                        updating=true;
                        try{
                            TreeSet<String> months=new TreeSet<>();for(Payment p:all)months.add(YearMonth.from(p.getDateTime()).toString());
                            month.removeAllItems();month.addItem("전체 기간");for(String m:months)month.addItem(m);month.setSelectedItem("전체 기간");
                        }finally{updating=false;}
                        refresh();
                        for(int i=0;i<paymentTable.getRowCount();i++)if(id.equals(paymentTable.getValueAt(i,0))){paymentTable.setRowSelectionInterval(i,i);break;}
                        sourceMode.setText("영수증 사진 구매 추가 · 소액·구독 후보 규칙 분석");showPage("home");
                        status.setText("새 구매 추가 완료 · "+payment.getMerchant()+" · "+money(payment.getTotalAmount())+" · 전체 "+all.size()+"건");
                        notifyBudgetExceeded();autoSaveWithHistory();
                    }catch(InterruptedException e){Thread.currentThread().interrupt();error("사진 분석이 중단되었습니다. 기존 구매 내역은 유지됩니다.");}
                    catch(ExecutionException e){error("새 구매 사진 분석 실패: "+safeMessage(e.getCause())+" 기존 구매 내역은 유지됩니다.");}
                    catch(RuntimeException e){error("새 구매 추가 실패: "+safeMessage(e)+" 기존 구매 내역을 확인하세요.");}
                    finally{setBusy(false);}
                }
            }.execute();
        }
        private void chooseImage(){
            Payment p=selectedPayment();if(p==null)return;
            JFileChooser chooser=new JFileChooser();chooser.setDialogTitle("선택한 결제에 연결할 영수증 이미지");
            chooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("영수증 이미지 PNG / JPG / JPEG","png","jpg","jpeg"));
            try {Path dir=Paths.get(receipts.getText().trim());if(Files.isDirectory(dir))chooser.setCurrentDirectory(dir.toFile());}catch(InvalidPathException ignored){}
            if(chooser.showOpenDialog(this)==JFileChooser.APPROVE_OPTION)connectChosenImage(p.getTransactionId(),chooser.getSelectedFile().toPath());
        }
        void connectChosenImage(String id,Path path){
            if(autoOcr.isSelected())analyzeImage(id,path);else connectImage(id,path);
        }
        void analyzeImage(String id,Path path){
            if(busy||loadingImages.contains(id))return;
            Payment target=null;for(Payment p:all)if(p.getTransactionId().equals(id)){target=p;break;}
            if(target==null)throw new IllegalArgumentException("사진을 분석할 결제가 없습니다.");
            final Payment payment=target;final int revision=receiptRevision;
            setBusy(true);status.setText("사진을 학교 LLM으로 분석 중 · 별도 OCR 프로그램은 사용하지 않습니다...");
            new SwingWorker<ImageJob,Void>(){
                @Override protected ImageJob doInBackground()throws Exception{
                    BufferedImage preview=readReceiptImage(path);
                    ImageReceiptAnalyzer.Result result=Objects.requireNonNull(imageTask.analyze(payment,path));
                    return new ImageJob(preview,result);
                }
                @Override protected void done(){
                    try{
                        ImageJob job=get();
                        if(revision!=receiptRevision||!all.contains(payment))return;
                        Payment selected=selectedPayment();String selectedId=selected==null?null:selected.getTransactionId();
                        // 이미지 LLM이 성공한 뒤 한 번에 반영합니다. 실패 시 기존 품목/사진은 유지됩니다.
                        validateReceiptReplacement(id,job.result);
                        payment.attachItems(job.result.items);imageResults.put(id,job.result);
                        receiptImages.put(id,path);previewCache.put(id,job.preview);previewErrors.remove(id);
                        patternAnalysis=true;refresh();
                        if(selectedId!=null)for(int i=0;i<paymentTable.getRowCount();i++)
                            if(selectedId.equals(paymentTable.getValueAt(i,0))){paymentTable.setRowSelectionInterval(i,i);break;}
                        sourceMode.setText("사진 직접 LLM 분석 · 소액·구독 후보 규칙 분석");
                        status.setText("사진 품목 추출 완료 · "+id+" · "+job.result.items.size()+"개 · "+imageSummary(payment,job.result));
                        autoSaveWithHistory();
                    }catch(InterruptedException e){Thread.currentThread().interrupt();error("사진 분석이 중단되었습니다. 기존 품목과 사진은 유지됩니다.");}
                    catch(ExecutionException e){error("사진 분석 실패: "+safeMessage(e.getCause())+" 기존 품목과 사진은 유지됩니다.");}
                    catch(RuntimeException e){error("사진 결과 반영 실패: "+safeMessage(e)+" 원본과 품목을 확인하세요.");}
                    finally{setBusy(false);showReceipt(selectedPayment());}
                }
            }.execute();
        }
        private void validateReceiptReplacement(String id,ImageReceiptAnalyzer.Result result){
            AnalysisStore.Snapshot before=snapshot();
            for(Payment p:before.payments)if(p.getTransactionId().equals(id))p.attachItems(result.items);
            Map<String,ImageReceiptAnalyzer.Result> results=new HashMap<>(imageResults);results.put(id,result);
            AnalysisStore.Snapshot changed=new AnalysisStore.Snapshot(before.payments,receiptImages,results,
                before.sourceMode,before.csvPath,before.receiptDirectory,before.selectedMonth,
                before.smallReport,before.subscriptionReport,before.receiptAnalysisNotes,before.threshold,before.inputMode,true,sheetName,monthlyBudgets);
            try{AnalysisStore.validate(changed);}catch(IOException e){throw new IllegalArgumentException(e.getMessage(),e);}
        }
        private String imageSummary(Payment p,ImageReceiptAnalyzer.Result result){
            return "결제 "+money(p.getTotalAmount())+" / 품목 "+money(result.itemTotal)+
                (p.getTotalAmount()==result.itemTotal?" · 합계 일치, 원본 확인 필요":" · 금액 차이 확인 필요");
        }
        private String matchLabel(Payment p){
            ImageReceiptAnalyzer.Result result=imageResults.get(p.getTransactionId());
            return !p.isMatched()?(p.isManualEntry()?"직접 입력 · 영수증 미확인":"미완료"):result!=null&&result.itemTotal!=p.getTotalAmount()?"확인 필요":"완료";
        }
        /** 원본 연결은 사용자가 선택한 결제에만 적용합니다. 금액 매칭이나 품목 인식은 수행하지 않습니다. */
        void connectImage(String id,Path path){
            if(busy||loadingImages.contains(id))return;
            boolean found=false;for(Payment p:all)if(p.getTransactionId().equals(id))found=true;
            if(!found)throw new IllegalArgumentException("이미지를 연결할 결제가 없습니다.");
            loadImage(id,path,true);
        }
        private void loadImage(String id,Path path,boolean manual){
            final int revision=receiptRevision;loadingImages.add(id);showImageControls();
            Payment selected=selectedPayment();if(selected!=null&&id.equals(selected.getTransactionId()))imageState.setText("이미지를 읽는 중입니다...\n품목 인식은 실행하지 않습니다.");
            new SwingWorker<BufferedImage,Void>(){
                @Override protected BufferedImage doInBackground()throws Exception{return readReceiptImage(path);}
                @Override protected void done(){
                    if(revision!=receiptRevision)return;
                    loadingImages.remove(id);
                    try{
                        BufferedImage image=get();if(manual)imageResults.remove(id);receiptImages.put(id,path);previewCache.put(id,image);previewErrors.remove(id);
                        if(manual){status.setText("원본 이미지 연결 완료 · 이 작업은 사진만 연결하며 기존 TXT 분석 결과는 유지됩니다.");autoSave();}
                    }catch(InterruptedException e){Thread.currentThread().interrupt();previewErrors.put(id,"이미지 읽기가 중단되었습니다.");}
                    catch(ExecutionException e){
                        if(!manual)previewErrors.put(id,safeMessage(e.getCause()));
                        error("이미지를 읽지 못했습니다: "+safeMessage(e.getCause())+". 기존 연결은 유지됩니다.");
                    }
                    showReceipt(selectedPayment());
                }
            }.execute();
        }
        private void showReceipt(Payment p){
            receiptView.setImage(null);
            if(p==null){imageState.setText("결제를 선택하면 원본 영수증을 확인할 수 있습니다.");showImageControls();return;}
            String id=p.getTransactionId();Path path=receiptImages.get(id);BufferedImage image=previewCache.get(id);
            if(loadingImages.contains(id))imageState.setText("이미지를 읽는 중입니다...\n품목 인식은 실행하지 않습니다.");
            else if(image!=null){
                receiptView.setImage(image);ImageReceiptAnalyzer.Result result=imageResults.get(id);
                imageState.setText(result!=null?"원본: "+path.getFileName()+"\n사진을 LLM으로 분석해 품목 "+result.items.size()+"개 추출\n"+imageSummary(p,result):
                    "원본: "+path.getFileName()+"\n이미지 표시 완료 · 사진 분석은 아직 실행하지 않았습니다.\n"+(p.isMatched()?"오른쪽은 기존 품목이며 이 사진에서 새로 추출한 결과가 아닙니다.":"현재 결제는 미매칭입니다. 자동 분석을 켜고 새 사진을 연결하거나 사진 다시 분석을 누르세요."));
            }else if(path==null)imageState.setText("연결된 원본 이미지가 없습니다.\n이미지 연결을 눌러 선택한 결제의 영수증을 지정하세요.");
            else if(previewErrors.containsKey(id))imageState.setText("원본을 표시할 수 없습니다.\n"+previewErrors.get(id)+"\n이미지 연결에서 다른 파일을 선택할 수 있습니다.");
            else loadImage(id,path,false);
            showImageControls();
        }
        private void showImageControls(){
            Payment p=selectedPayment();boolean selected=p!=null;
            boolean loading=selected&&loadingImages.contains(p.getTransactionId());
            autoOcr.setEnabled(!busy);
            retryOcr.setEnabled(selected&&!busy&&!loading&&receiptImages.containsKey(p.getTransactionId()));
            ocrTextButton.setEnabled(selected&&!busy&&imageResults.containsKey(p.getTransactionId()));
            imageButton.setEnabled(selected&&!busy&&!loading);
            clearImage.setEnabled(selected&&!busy&&!loading&&receiptImages.containsKey(p.getTransactionId()));
            zoomButton.setEnabled(selected&&!busy&&!loading&&previewCache.containsKey(p.getTransactionId()));
        }
        private void zoomImage(){
            Payment p=selectedPayment();if(p==null)return;BufferedImage image=previewCache.get(p.getTransactionId());if(image==null)return;
            JDialog dialog=new JDialog(SwingUtilities.getWindowAncestor(this),"영수증 확대 보기",Dialog.ModalityType.MODELESS);
            JLabel picture=new JLabel();picture.setHorizontalAlignment(SwingConstants.CENTER);
            JSlider scale=new JSlider(25,150,75);scale.setMajorTickSpacing(25);scale.setPaintTicks(true);scale.setPaintLabels(true);
            Runnable resize=()->{double factor=scale.getValue()/100.0;picture.setIcon(new ImageIcon(image.getScaledInstance(Math.max(1,(int)(image.getWidth()*factor)),Math.max(1,(int)(image.getHeight()*factor)),Image.SCALE_SMOOTH)));};
            scale.addChangeListener(e->{if(!scale.getValueIsAdjusting())resize.run();});resize.run();
            dialog.add(new JScrollPane(picture),BorderLayout.CENTER);dialog.add(scale,BorderLayout.SOUTH);dialog.setSize(700,780);
            dialog.setLocationRelativeTo(this);dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);dialog.setVisible(true);
        }
        private JTabbedPane reports() {
            smallSummaryTable.setName("smallSummaryTable");smallMerchantTable.setName("smallMerchantTable");subscriptionTable.setName("subscriptionTable");
            smallTableNote.setName("smallTableNote");subscriptionTableNote.setName("subscriptionTableNote");
            JPanel smallView=white(new BorderLayout(0,10));smallView.setBorder(BorderFactory.createEmptyBorder(12,12,12,12));
            JPanel summary=white(new BorderLayout(0,8));summary.add(smallTableNote,BorderLayout.NORTH);
            JScrollPane totals=scroll(smallSummaryTable);totals.setPreferredSize(new Dimension(0,75));summary.add(totals,BorderLayout.CENTER);
            smallView.add(summary,BorderLayout.NORTH);smallView.add(scroll(smallMerchantTable),BorderLayout.CENTER);
            JPanel subscriptions=white(new BorderLayout(0,10));subscriptions.setBorder(BorderFactory.createEmptyBorder(12,12,12,12));
            JPanel notes=white(new GridLayout(0,1,0,6));notes.add(subscriptionTableNote);
            notes.add(label("동일 가맹점의 반복 결제 후보입니다. 실제 구독이나 다음 청구일을 확정하지 않습니다.",12));
            subscriptions.add(notes,BorderLayout.NORTH);subscriptions.add(scroll(subscriptionTable),BorderLayout.CENTER);
            JTabbedPane smallModes=new JTabbedPane();smallModes.setName("smallReportViews");smallModes.addTab("표",smallView);smallModes.addTab("텍스트",new JScrollPane(smallReport));
            JTabbedPane subscriptionModes=new JTabbedPane();subscriptionModes.setName("subscriptionReportViews");subscriptionModes.addTab("표",subscriptions);subscriptionModes.addTab("텍스트",new JScrollPane(subReport));
            JTabbedPane p=new JTabbedPane();p.setName("analysisTabs");p.addTab("소액 지출",smallModes);p.addTab("정기 구독",subscriptionModes);
            smallReport.setText("분석 실행 후 전체 기간의 결과가 표시됩니다.");subReport.setText("분석 실행 후 전체 기간의 구독 후보가 표시됩니다.");
            smallMerchantTable.getColumnModel().getColumn(0).setPreferredWidth(280);
            subscriptionTable.getColumnModel().getColumn(0).setPreferredWidth(220);
            subscriptionTable.getColumnModel().getColumn(4).setPreferredWidth(130);subscriptionTable.getColumnModel().getColumn(5).setPreferredWidth(140);
            return p;
        }
        /** 저장된 원본 결제로 다시 계산하므로 이전 .sems도 표로 볼 수 있습니다. 텍스트 보고서는 그대로 유지합니다. */
        private void refreshReportTables(){
            long limit=((Number)threshold.getValue()).longValue(),totalAmount=0,smallAmount=0;
            Map<String,long[]> merchants=new TreeMap<>();
            for(Payment p:all)totalAmount=Math.addExact(totalAmount,p.getTotalAmount());
            List<Payment> smallPayments=new SmallPaymentAnalyzer(limit).filterSmallPayments(all);
            for(Payment p:smallPayments){
                smallAmount=Math.addExact(smallAmount,p.getTotalAmount());
                String merchant=p.getMerchant().trim();if(merchant.isEmpty())merchant="(가맹점 없음)";
                long[] values=merchants.computeIfAbsent(merchant,k->new long[2]);values[0]++;values[1]=Math.addExact(values[1],p.getTotalAmount());
            }
            List<Object[]> summary=new ArrayList<>();
            if(!all.isEmpty())summary.add(new Object[]{limit,all.size(),smallPayments.size(),smallAmount,totalAmount==0?0.0:Math.round(smallAmount*1000.0/totalAmount)/10.0});
            replaceRows(smallSummary,summary);
            List<Object[]> merchantValues=new ArrayList<>();
            for(Map.Entry<String,long[]> e:merchants.entrySet())merchantValues.add(new Object[]{e.getKey(),Math.toIntExact(e.getValue()[0]),e.getValue()[1]});
            replaceRows(smallMerchants,merchantValues);
            List<Object[]> candidates=new ArrayList<>();
            for(SubscriptionAnalyzer.Candidate c:new SubscriptionAnalyzer().findCandidates(all))candidates.add(new Object[]{c.merchant,c.cycle,c.averageAmount,c.paymentCount,c.lastPaymentDate.toString(),c.nextExpectedDate.toString()});
            replaceRows(subscriptionRows,candidates);
            smallTableNote.setText(all.isEmpty()?"등록 내역이 없습니다.":"규칙 집계 · 전체 기간 · 소액 "+smallPayments.size()+"건 · 가맹점 "+merchants.size()+"곳 · 표 머리글로 정렬");
            subscriptionTableNote.setText(all.isEmpty()?"등록 내역이 없습니다.":"규칙 집계 · 전체 기간 · 구독 후보 "+candidates.size()+"곳"+(candidates.isEmpty()?" · 조건을 만족하는 후보가 없습니다.":""));
        }
        private void choose(boolean folder) {
            JFileChooser chooser=new JFileChooser();chooser.setFileSelectionMode(folder?JFileChooser.DIRECTORIES_ONLY:JFileChooser.FILES_ONLY);
            if (!folder) chooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("결제 CSV","csv"));
            if(chooser.showOpenDialog(this)==JFileChooser.APPROVE_OPTION)
                (folder?receipts:csv).setText(chooser.getSelectedFile().getAbsolutePath());
        }
        private void analyze() {
            if(busy)return;
            final Path csvPath, dir;
            try {csvPath=Paths.get(csv.getText().trim());dir=Paths.get(receipts.getText().trim());}
            catch(InvalidPathException e){error("선택 경로를 확인하세요.");return;}
            final long limit=((Number)threshold.getValue()).longValue();
            final boolean llmAnalysis=task==null&&inputMode.getSelectedIndex()==2;
            final boolean realCsv=task==null&&inputMode.getSelectedIndex()==1;
            final AnalysisTask work=task!=null?task:llmAnalysis?(c,d,t)->GuiWorkflow.analyzeReceipts(c,d,t,llmFactory,this::reviewCsvIncoming):realCsv?(c,d,t)->GuiWorkflow.readCsv(c,d,t,this::reviewCsvIncoming):sampleTask();
            setBusy(true);status.setText(llmAnalysis?"영수증 텍스트를 LLM으로 분석하고 있습니다. 결제별 요청으로 시간이 걸릴 수 있습니다...":realCsv?"CSV를 읽고 있습니다...":"분석 중 · 샘플 데이터를 처리하고 있습니다...");
            new SwingWorker<AnalysisResult,Void>() {
                @Override protected AnalysisResult doInBackground() throws Exception {return work.analyze(csvPath,dir,limit);}
                @Override protected void done() {
                    try {
                        AnalysisResult result=get();
                        // 결과가 완성된 뒤에만 기존 화면 데이터를 교체합니다.
                        Objects.requireNonNull(result);
                        long checkPayments=0,checkItems=0;
                        for(Payment p:result.payments){
                            Objects.requireNonNull(p);checkPayments=Math.addExact(checkPayments,p.getTotalAmount());
                            if(p.isMatched()||p.isManualEntry())for(ReceiptItem item:p.getItems())checkItems=Math.addExact(checkItems,item.getAmount());
                        }
                        all=new ArrayList<>(result.payments);
                        patternAnalysis=result.patternAnalysis;receiptAnalysisNotes=result.receiptAnalysisNotes;
                        releaseRestoredImages();
                        receiptRevision++;imageResults.clear();receiptImages.clear();previewCache.clear();previewErrors.clear();loadingImages.clear();
                        for(Payment p:all){Path path=result.receiptImages.get(p.getTransactionId());if(path!=null)receiptImages.put(p.getTransactionId(),path);}
                        smallReport.setText(result.smallReport);smallReport.setCaretPosition(0);
                        subReport.setText(result.subscriptionReport);subReport.setCaretPosition(0);
                        String previous=(String)month.getSelectedItem();TreeSet<String> months=new TreeSet<>();for(Payment p:all)months.add(YearMonth.from(p.getDateTime()).toString());
                        updating=true;month.removeAllItems();month.addItem("전체 기간");for(String m:months)month.addItem(m);
                        month.setSelectedItem(months.contains(previous)?previous:"전체 기간");updating=false;refresh();
                        showPage("home");
                        sourceMode.setText(llmAnalysis?"영수증 TXT LLM 분석 · 소액·구독 후보 규칙 분석":realCsv?"CSV·소액·구독 후보 규칙 분석 · LLM 미사용":"샘플 데이터 · 소액·구독 후보 규칙 분석");
                        status.setText(llmAnalysis?"LLM 분석 완료 · 결제 "+all.size()+"건 / 품목 연결 "+all.stream().filter(Payment::isMatched).count()+"건 · 실패·누락·금액 차이는 분석 결과에서 확인":realCsv?"CSV 불러오기 완료 · 결제 "+all.size()+"건 · 자동 품목 매칭/API 호출 없음":"완료 · 팀 샘플 결제 "+all.size()+"건 · 실제 파일/API 미사용");
                        notifyBudgetExceeded();autoSaveWithHistory();
                    } catch(InterruptedException e){Thread.currentThread().interrupt();error("작업이 중단되었습니다. 기존 데이터는 유지됩니다.");}
                    catch(ExecutionException e){if(e.getCause() instanceof ImportCancelledException)status.setText("CSV 가져오기를 취소했습니다. 기존 가계부와 예산은 유지됩니다.");else error("분석 실패: "+safeMessage(e.getCause()));}
                    catch(RuntimeException e){error("결과 표시 실패: "+safeMessage(e));}
                    finally{updating=false;setBusy(false);}
                }
            }.execute();
        }
        private List<Payment> reviewCsvIncoming(List<Payment> incoming)throws IOException{
            final List<Payment> existing=Collections.unmodifiableList(new ArrayList<>(all));
            final List<DuplicatePaymentDetector.Warning> warnings=DuplicatePaymentDetector.find(incoming,existing);
            if(warnings.isEmpty())return incoming;
            java.util.concurrent.atomic.AtomicReference<List<Payment>> selected=new java.util.concurrent.atomic.AtomicReference<>();
            try{SwingUtilities.invokeAndWait(()->selected.set(duplicateReview.review(Collections.unmodifiableList(incoming),existing,warnings)));}
            catch(InterruptedException e){Thread.currentThread().interrupt();throw new IOException("중복 확인이 중단되었습니다.",e);}
            catch(java.lang.reflect.InvocationTargetException e){throw new IOException("중복 확인 실패: "+safeMessage(e.getCause()),e);}
            if(selected.get()==null)throw new ImportCancelledException();
            if(selected.get().isEmpty())throw new IOException("가져올 내역이 없습니다. 기존 가계부를 유지합니다.");
            return selected.get();
        }
        void setMonthlyBudget(String key,long amount){
            if(busy)return;
            YearMonth parsed=YearMonth.parse(key);
            if(!parsed.toString().equals(key)||amount<0)throw new IllegalArgumentException("예산 월과 0 이상의 금액을 확인하세요.");
            if(!monthlyBudgets.containsKey(key)&&monthlyBudgets.size()>=1200)throw new IllegalArgumentException("예산은 최대 1,200개월까지 설정할 수 있습니다.");
            monthlyBudgets.put(key,amount);warnedBudgetMonths.remove(key);refreshBudgets();notifyBudgetExceeded();autoSave();
        }
        void removeMonthlyBudget(String key){
            if(busy)return;YearMonth.parse(key);monthlyBudgets.remove(key);warnedBudgetMonths.remove(key);refreshBudgets();
            // 마지막 예산을 해제해 빈 가계부가 되어도 해제 상태를 저장합니다.
            unsavedChanges=true;pendingSave=true;SwingUtilities.invokeLater(()->{if(!busy&&pendingSave){pendingSave=false;saveSnapshot(null,false,null);}});
        }
        private void refreshBudgets(){
            budgetPanel.refresh();
            String selected=(String)month.getSelectedItem();String key=selected==null||"전체 기간".equals(selected)?YearMonth.now().toString():selected;
            MonthlyBudgetAnalyzer.Summary b=MonthlyBudgetAnalyzer.summarize(YearMonth.parse(key),monthlyBudgets.get(key),all);
            budgetStatus.setText(key+" 예산 · "+(b.budget==null?"미설정 · 예산 관리에서 설정하세요.":"사용 "+money(b.spent)+" / "+money(b.budget)+" · 잔액 "+money(b.remaining)+" · "+b.usageText()+(b.isOver()?" · 예산 초과":"")));
            budgetStatus.setToolTipText(budgetStatus.getText());budgetStatus.setForeground(b.isOver()?new Color(180,35,35):INK);
        }
        private void notifyBudgetExceeded(){
            StringBuilder message=new StringBuilder();
            Map<String,Long> totals=MonthlyBudgetAnalyzer.totalsByMonth(all);
            for(Map.Entry<String,Long> entry:monthlyBudgets.entrySet()){
                MonthlyBudgetAnalyzer.Summary b=MonthlyBudgetAnalyzer.summarize(YearMonth.parse(entry.getKey()),entry.getValue(),totals.getOrDefault(entry.getKey(),0L));
                if(b.isOver()){if(warnedBudgetMonths.add(entry.getKey()))message.append(entry.getKey()).append(" · 예산 ").append(money(b.budget)).append(" / 사용 ").append(money(b.spent)).append(" / 초과 ").append(money(-b.remaining)).append('\n');}
                else warnedBudgetMonths.remove(entry.getKey());
            }
            if(message.length()>0)budgetAlert.accept(message.toString());
        }
        private void setBusy(boolean value) {
            analysisBusy=value;
            updateBusyControls();
            if(!value)drainAutoSave();
        }
        private void updateBusyControls(){
            busy=analysisBusy||storageBusy;
            boolean value=busy;
            budgetPanel.setEditingEnabled(!value);
            addPurchase.setEnabled(!value);manualButton.setEnabled(!value);newSheetButton.setEnabled(!value);
            importMenu.setEnabled(!value);importShortcut.setEnabled(!value);
            saveAnalysis.setEnabled(!value);loadAnalysis.setEnabled(!value);loadRecent.setEnabled(!value);clearData.setEnabled(!value);
            for(Component c:new Component[]{run,chooseCsv,chooseDir,csv,receipts,month,threshold})c.setEnabled(!value);
            inputMode.setEnabled(!value&&task==null);connectionButton.setEnabled(!value);visionCheckButton.setEnabled(!value);
            setCursor(value?Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR):Cursor.getDefaultCursor());
            showImageControls();
        }
        /** GUI의 현재 내용을 저장용 복사본으로 만듭니다. API 재요청은 하지 않습니다. */
        private AnalysisStore.Snapshot snapshot() {
            return new AnalysisStore.Snapshot(all, receiptImages, imageResults,
                sourceMode.getText(), csv.getText(), receipts.getText(),
                String.valueOf(month.getSelectedItem()), smallReport.getText(), subReport.getText(),
                receiptAnalysisNotes, ((Number)threshold.getValue()).longValue(),
                inputMode.getSelectedIndex(), patternAnalysis,sheetName,monthlyBudgets);
        }

        /** 파일 I/O는 항상 작업 스레드에서 실행하고 결과 반영만 EDT에서 수행합니다. */
        private <T> void runStorage(StorageTask<T> work,java.util.function.Consumer<T> success,
                java.util.function.Consumer<Throwable> failure){
            if(storageBusy)throw new IllegalStateException("저장 작업이 진행 중입니다.");
            storageBusy=true;updateBusyControls();
            new SwingWorker<T,Void>(){
                @Override protected T doInBackground()throws Exception{return work.run();}
                @Override protected void done(){
                    try{success.accept(get());}
                    catch(InterruptedException e){Thread.currentThread().interrupt();failure.accept(e);}
                    catch(ExecutionException e){failure.accept(e.getCause());}
                    catch(RuntimeException e){failure.accept(e);}
                    finally{storageBusy=false;updateBusyControls();drainAutoSave();}
                }
            }.execute();
        }
        private void inspectSavedAnalyses(){
            String initial=status.getText();
            new SwingWorker<String,Void>(){
                @Override protected String doInBackground()throws Exception{
                    Optional<Path> old=AnalysisStore.archiveLegacyRecentFile();
                    return old.isPresent()?"이전 분석 파일을 날짜별 이력으로 옮겼습니다. 저장한 가계부 열기로 열 수 있습니다.":
                        AnalysisStore.latestSavedFile().isPresent()?"저장된 분석이 있습니다. 최신 자동 저장본 열기로 다시 열 수 있습니다.":initial;
                }
                @Override protected void done(){try{if(status.getText().equals(initial))status.setText(get());}catch(Exception e){/* 분석은 계속 사용할 수 있습니다. */}}
            }.execute();
        }
        void autoSave(){queueAutoSave(false);}
        private void autoSaveWithHistory(){queueAutoSave(true);}
        private void queueAutoSave(boolean history){
            if(all.isEmpty()&&monthlyBudgets.isEmpty()||restoringAnalysis)return;
            unsavedChanges=true;pendingSave=true;pendingHistory|=history;
            // 한 EDT 이벤트에서 연속 변경된 값은 최종 상태를 묶어 저장합니다.
            SwingUtilities.invokeLater(this::drainAutoSave);
        }
        private void drainAutoSave(){
            if(analysisBusy||storageBusy||restoringAnalysis||!pendingSave||all.isEmpty()&&monthlyBudgets.isEmpty())return;
            final boolean newHistory=pendingHistory;
            pendingSave=false;pendingHistory=false;
            saveSnapshot(null,newHistory,null);
        }
        /** target가 null이면 날짜별 자동 저장, 경로가 있으면 사용자가 선택한 저장입니다. */
        void saveAnalysisTo(Path target){
            if(busy)return;
            saveSnapshot(Objects.requireNonNull(target),false,null);
        }
        private void saveSnapshot(Path target,boolean newHistory,Runnable afterSave){
            final AnalysisStore.Snapshot data=snapshot();
            final Path history=activeHistoryFile;
            final String previous=status.getText();
            status.setText("분석 결과와 사진을 저장하는 중입니다...");
            runStorage(()->{
                if(target!=null){analysisStore.save(target,data);return target;}
                if(newHistory||history==null)return analysisStore.saveHistory(data);
                analysisStore.save(history,data);return history;
            },saved->{
                if(target==null)activeHistoryFile=saved;
                unsavedChanges=false;
                status.setText(target==null?previous+" · 자동 저장: "+saved.getFileName():"분석 결과 저장 완료 · "+saved.toAbsolutePath());
                if(afterSave!=null)afterSave.run();
            },error->{
                unsavedChanges=true;
                status.setText("가계부 저장 실패: "+safeMessage(error)+" · 현재 화면과 기존 저장본은 유지됩니다.");
                if(!GraphicsEnvironment.isHeadless())JOptionPane.showMessageDialog(this,status.getText(),"저장 확인",JOptionPane.WARNING_MESSAGE);
            });
        }
        /** 저장 실패 상태에서 창을 닫으면 재시도·저장 없이 종료·취소 중 선택합니다. */
        void requestClose(Runnable close){
            if(busy){status.setText("작업 중입니다. 작업이 끝난 뒤 다시 종료해 주세요.");return;}
            if(!unsavedChanges){close.run();return;}
            if(!GraphicsEnvironment.isHeadless()){
                Object[] choices={"다시 저장 후 종료","저장하지 않고 종료","취소"};
                int choice=JOptionPane.showOptionDialog(this,"아직 저장하지 못한 변경 사항이 있습니다.","종료 확인",JOptionPane.DEFAULT_OPTION,JOptionPane.WARNING_MESSAGE,null,choices,choices[0]);
                if(choice==1){close.run();return;}if(choice!=0)return;
            }
            saveSnapshot(null,false,close);
        }
        private void loadLatestAnalysis(){
            if(busy||!confirmRestore())return;
            loadStoredAnalysis(null);
        }
        private boolean confirmRestore(){
            return all.isEmpty()&&monthlyBudgets.isEmpty()&&!unsavedChanges||GraphicsEnvironment.isHeadless()||JOptionPane.showConfirmDialog(this,
                "현재 가계부 내역과 예산을 저장된 내용으로 교체할까요?\n저장하지 못한 내용이 있다면 먼저 가계부 저장을 이용하세요.",
                "저장한 가계부 열기",JOptionPane.YES_NO_OPTION)==JOptionPane.YES_OPTION;
        }
        private void releaseRestoredImages(){
            AnalysisStore.Snapshot old=restoredSnapshot;restoredSnapshot=null;
            if(old!=null)new SwingWorker<Void,Void>(){
                @Override protected Void doInBackground()throws Exception{old.close();return null;}
            }.execute();
        }

        /** 화면의 현재 데이터만 초기화합니다. 원본 파일과 기존 .sems 저장 파일은 변경하지 않습니다. */
        private void clearCurrentData() {
            if (busy) return;
            boolean hasCurrentData = !monthlyBudgets.isEmpty() || !all.isEmpty() || !imageResults.isEmpty() || !receiptImages.isEmpty();
            if (hasCurrentData && !GraphicsEnvironment.isHeadless() && JOptionPane.showConfirmDialog(this,
                    "현재 결제 내역, 예산 설정, 품목, 분석 보고서, 영수증 연결과 입력 경로를 모두 비울까요?\n"
                    + "저장하지 않은 변경 사항은 사라집니다.\n"
                    + "기존 .sems 저장 파일과 원본 CSV·영수증 파일은 삭제되지 않습니다.",
                    "현재 데이터 초기화", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE)
                    != JOptionPane.YES_OPTION) return;

            restoringAnalysis = true; // 입력값 리셋 중 변경 리스너의 자동 저장 방지
            updating = true;
            try {
                receiptRevision++; // 화면에 남은 비동기 이미지 읽기 작업의 이전 결과 무효화
                activeHistoryFile = null; // 새 분석은 새 파일로 저장되도록 이전 기록과 분리
                pendingSave=false;pendingHistory=false;unsavedChanges=false;
                releaseRestoredImages();
                all = new ArrayList<>();monthlyBudgets.clear();warnedBudgetMonths.clear();
                rows = new ArrayList<>();
                patternAnalysis = false;
                receiptAnalysisNotes = "";
                receiptImages.clear();
                imageResults.clear();
                previewCache.clear();
                previewErrors.clear();
                loadingImages.clear();
                csv.setText("");
                receipts.setText("");
                threshold.setValue(10000);
                if (task == null) inputMode.setSelectedIndex(1); // 새로운 CSV를 쉽게 선택하도록 함
                month.removeAllItems();
                month.addItem("전체 기간");
                month.setSelectedIndex(0);
                refresh(); // 결제/품목 표, 차트, 금액 합계, 최근 구매 및 미리보기 초기화
                smallReport.setText("분석 실행 후 전체 기간의 결과가 표시됩니다.");
                subReport.setText("분석 실행 후 전체 기간의 구독 후보가 표시됩니다.");
                smallReport.setCaretPosition(0);
                subReport.setCaretPosition(0);
                recentTitle.setText("최근 구매 · 데이터를 불러오면 표시됩니다");
                sourceMode.setText("새 분석 대기 중 · 현재 데이터 없음");
                connectionStatus.setText("텍스트 확인은 인사만, 이미지 확인은 숫자 테스트 그림만 보냅니다.\n"
                        + "실제 영수증 사진은 구매 내역의 자동 분석에서 학교 서버로 전송됩니다.");
                showPage("import");
                status.setText("현재 데이터를 비웠습니다. CSV 또는 영수증을 새로 입력하세요. 기존 .sems 저장본은 유지됩니다.");
            } finally {
                updating = false;
                restoringAnalysis = false;
            }
            // 비어 있는 상태는 저장하지 않으며, 기존 개별 분석 파일도 유지합니다.
        }

        private void chooseSaveAnalysis() {
            if (busy) return;
            JFileChooser chooser = new JFileChooser();
            chooser.setDialogTitle("가계부 저장");
            chooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("스마트 지출 분석 파일 (*.sems)", "sems"));
            chooser.setSelectedFile(new java.io.File("지출분석.sems"));
            if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
            Path target = chooser.getSelectedFile().toPath();
            if (!target.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".sems"))
                target = target.resolveSibling(target.getFileName().toString() + ".sems");
            if (Files.exists(target) && JOptionPane.showConfirmDialog(this,
                    "같은 이름의 저장 파일이 있습니다. 덮어쓸까요?", "저장 확인", JOptionPane.YES_NO_OPTION)
                    != JOptionPane.YES_OPTION) return;
            saveAnalysisTo(target);
        }

        private void chooseLoadAnalysis() {
            if (busy) return;
            JFileChooser chooser = new JFileChooser();
            chooser.setDialogTitle("저장된 분석 결과 불러오기");
            chooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("스마트 지출 분석 파일 (*.sems)", "sems"));
            Path folder = AnalysisStore.analysisDirectory();
            if (Files.isDirectory(folder)) chooser.setCurrentDirectory(folder.toFile());
            if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION)
                restoreAnalysis(chooser.getSelectedFile().toPath());
        }

        void restoreAnalysis(Path path){
            if(busy||!confirmRestore())return;
            loadStoredAnalysis(Objects.requireNonNull(path));
        }
        private void loadStoredAnalysis(Path path){
            final AnalysisStore.Snapshot previous=snapshot();
            final Path oldHistory=activeHistoryFile;
            final boolean oldDirty=unsavedChanges;
            final AnalysisStore.Snapshot oldResources=restoredSnapshot;
            final Map<String,BufferedImage> oldPreviews=new HashMap<>(previewCache);
            final Map<String,String> oldErrors=new HashMap<>(previewErrors);
            Payment selected=selectedPayment();final String oldSelected=selected==null?null:selected.getTransactionId();
            status.setText("저장된 분석과 사진을 불러오는 중입니다...");
            runStorage(()->{
                Path chosen=path;
                if(chosen==null)chosen=AnalysisStore.latestSavedFile().orElseThrow(()->new IOException("불러올 분석 파일이 없습니다."));
                return analysisStore.load(chosen);
            },loaded->{
                restoringAnalysis=true;
                try{
                    // load에서 검증이 끝난 결과만 반영합니다. 화면 반영 오류에도 직전 상태로 복구합니다.
                    applySnapshot(loaded);
                    restoredSnapshot=loaded;
                    activeHistoryFile=null;unsavedChanges=false;pendingSave=false;pendingHistory=false;
                    status.setText("저장한 가계부 불러오기 완료 · 결제 "+all.size()+"건 · 원본 CSV/API 재요청 없음");
                    if(oldResources!=null)new SwingWorker<Void,Void>(){@Override protected Void doInBackground()throws Exception{oldResources.close();return null;}}.execute();
                }catch(RuntimeException e){
                    applySnapshot(previous);
                    previewCache.putAll(oldPreviews);previewErrors.putAll(oldErrors);
                    if(oldSelected!=null)selectPaymentById(oldSelected);
                    activeHistoryFile=oldHistory;unsavedChanges=oldDirty;restoredSnapshot=oldResources;
                    new SwingWorker<Void,Void>(){@Override protected Void doInBackground()throws Exception{loaded.close();return null;}}.execute();
                    error("분석 화면 복원 실패: "+safeMessage(e)+" · 기존 결과를 복구했습니다.");
                }finally{updating=false;restoringAnalysis=false;}
            },e->error("분석 파일 불러오기 실패: "+safeMessage(e)+" · 현재 결과는 유지됩니다."));
        }
        private void selectPaymentById(String id){
            for(int i=0;i<paymentTable.getRowCount();i++)if(id.equals(paymentTable.getValueAt(i,0))){paymentTable.setRowSelectionInterval(i,i);break;}
        }
        private void applySnapshot(AnalysisStore.Snapshot loaded){
            receiptRevision++;
            monthlyBudgets.clear();monthlyBudgets.putAll(loaded.monthlyBudgets);warnedBudgetMonths.clear();
            for(Map.Entry<String,Long> b:monthlyBudgets.entrySet())if(MonthlyBudgetAnalyzer.summarize(YearMonth.parse(b.getKey()),b.getValue(),loaded.payments).isOver())warnedBudgetMonths.add(b.getKey());
            sheetName=loaded.sheetName;sheetLabel.setText("현재 가계부 · "+sheetName);sheetLabel.setToolTipText(sheetName);
            all=new ArrayList<>(loaded.payments);patternAnalysis=loaded.patternAnalysis;receiptAnalysisNotes=loaded.receiptAnalysisNotes;
            receiptImages.clear();receiptImages.putAll(loaded.receiptImages);
            imageResults.clear();imageResults.putAll(loaded.imageResults);
            previewCache.clear();previewErrors.clear();loadingImages.clear();
            csv.setText(loaded.csvPath);receipts.setText(loaded.receiptDirectory);
            threshold.setValue(Math.toIntExact(loaded.threshold));inputMode.setSelectedIndex(loaded.inputMode);
            TreeSet<String> months=new TreeSet<>();for(Payment p:all)months.add(YearMonth.from(p.getDateTime()).toString());
            updating=true;
            try{
                month.removeAllItems();month.addItem("전체 기간");for(String m:months)month.addItem(m);
                month.setSelectedItem(months.contains(loaded.selectedMonth)?loaded.selectedMonth:"전체 기간");
            }finally{updating=false;}
            refresh();smallReport.setText(loaded.smallReport);subReport.setText(loaded.subscriptionReport);
            smallReport.setCaretPosition(0);subReport.setCaretPosition(0);sourceMode.setText(loaded.sourceMode);showPage("home");
        }

        private void error(String text) {
            status.setText(text);
            if(!GraphicsEnvironment.isHeadless())JOptionPane.showMessageDialog(this,text,"처리 오류",JOptionPane.ERROR_MESSAGE);
        }
        private void refresh() {
            refreshReportTables();refreshBudgets();
            if(patternAnalysis){
                long limit=((Number)threshold.getValue()).longValue();
                StringBuilder notes=new StringBuilder();
                if(!receiptAnalysisNotes.isEmpty())notes.append("\n\n[TXT 일괄 분석 당시 결과]\n").append(receiptAnalysisNotes);
                if(!imageResults.isEmpty()){
                    notes.append("\n\n[사진 직접 LLM 분석 결과 · 원본과 비교 필요]\n");
                    for(Payment p:all){ImageReceiptAnalyzer.Result result=imageResults.get(p.getTransactionId());
                        if(result!=null)notes.append(p.getTransactionId()).append(": ").append(result.items.size()).append("개 · ").append(imageSummary(p,result)).append('\n');}
                }
                smallReport.setText("[불러온 전체 기간 기준]\n"+new SmallPaymentAnalyzer(limit).analyzePattern(all)+notes);
                subReport.setText(new SubscriptionAnalyzer().detectSubscriptions(all));
                smallReport.setCaretPosition(0);subReport.setCaretPosition(0);
                subscriptionValue.setText(new SubscriptionAnalyzer().findCandidates(all).size()+"곳");
            }else subscriptionValue.setText(all.isEmpty()?"분석 전":"외부 분석");
            String selected=(String)month.getSelectedItem(); rows=new ArrayList<>();
            for(Payment p:all)if("전체 기간".equals(selected)||YearMonth.from(p.getDateTime()).toString().equals(selected))rows.add(p);
            rows.sort(Comparator.comparing(Payment::getDateTime).reversed());
            refreshing=true;
            try {
            paymentTable.clearSelection();items.setRowCount(0);
            List<Object[]> paymentValues=new ArrayList<>();
            long sum=0,smallSum=0;int count=0;Map<String,Long> categories=new TreeMap<>();
            for(Payment p:rows){
                paymentValues.add(new Object[]{p.getTransactionId(),p.getDateTime().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")),p.getMerchant(),p.getTotalAmount(),matchLabel(p)});
                sum=Math.addExact(sum,p.getTotalAmount());if(p.getTotalAmount()<=((Number)threshold.getValue()).longValue())smallSum=Math.addExact(smallSum,p.getTotalAmount());
                if(p.isMatched())count++;
                if(p.isMatched()||p.isManualEntry())for(ReceiptItem item:p.getItems())categories.merge(item.getCategory(),item.getAmount(),Math::addExact);
            }
            replaceRows(payments,paymentValues);
            total.setText(money(sum));small.setText(money(smallSum));matched.setText("등록 "+rows.size()+"건 · 영수증 연결 "+count+"건");pie.setTotals(categories);
            updatingRecent=true;
            try {
                recentTable.clearSelection();List<Object[]> recentValues=new ArrayList<>();
                for(Payment p:rows.subList(0,Math.min(5,rows.size()))){
                    StringJoiner names=new StringJoiner(", ");
                    for(ReceiptItem item:p.getItems())names.add(item.getItemName());
                    recentValues.add(new Object[]{p.getDateTime().format(DateTimeFormatter.ofPattern("MM-dd HH:mm")),p.getMerchant(),
                        p.isMatched()||p.isManualEntry()?names.toString():"영수증 미매칭",p.getTotalAmount(),matchLabel(p)});
                }
                replaceRows(recent,recentValues);
                recentTitle.setText("최근 구매 · "+recent.getRowCount()+"건 / 전체 "+rows.size()+"건");
            } finally {updatingRecent=false;}
            } finally {refreshing=false;}
            if(!rows.isEmpty())paymentTable.setRowSelectionInterval(0,0);else selectPayment();
        }
        /** 행을 한 번에 교체해 정렬기와 선택 상태가 중간 행 개수를 참조하지 않도록 합니다. */
        private void replaceRows(DefaultTableModel model,List<Object[]> values){
            Vector<Vector> rows=model.getDataVector();rows.clear();
            for(Object[] value:values)rows.add(new Vector<Object>(Arrays.asList(value)));
            model.fireTableDataChanged();
        }
        private void openRecent(){
            int view=recentTable.getSelectedRow();if(view<0)return;
            int modelRow=recentTable.convertRowIndexToModel(view);if(modelRow>=rows.size())return;
            showPage("history");
            int target=paymentTable.convertRowIndexToView(modelRow);paymentTable.setRowSelectionInterval(target,target);
            paymentTable.scrollRectToVisible(paymentTable.getCellRect(target,0,true));
        }
        private void selectPayment() {
            items.setRowCount(0);int selected=paymentTable.getSelectedRow();
            if(selected<0){itemTitle.setText("결제를 선택하면 품목이 표시됩니다");showReceipt(null);return;}
            int row=paymentTable.convertRowIndexToModel(selected);if(row>=rows.size())return;Payment p=rows.get(row);
            itemTitle.setText(p.getMerchant()+" · "+p.getTransactionId()+(p.isMatched()?" · 품목 "+p.getItems().size()+"개":p.isManualEntry()?" · 직접 입력 품목 "+p.getItems().size()+"개 · 영수증 미확인":" · 매칭된 영수증 없음"));
            for(ReceiptItem item:p.getItems())items.addRow(new Object[]{item.getItemName(),item.getUnitPrice(),item.getQuantity(),item.getCategory(),item.getAmount()});
            showReceipt(p);
        }
    }

    /** 표시용으로 축소해서 읽습니다. 원본 파일을 변경하거나 외부로 전송하지 않습니다. */
    static BufferedImage readReceiptImage(Path path)throws IOException{
        if(!Files.isRegularFile(path))throw new IOException("이미지 파일이 없습니다.");
        if(Files.size(path)>20L*1024*1024)throw new IOException("20MB 이하 이미지를 선택하세요.");
        String name=path.getFileName().toString().toLowerCase(Locale.ROOT);
        if(!(name.endsWith(".png")||name.endsWith(".jpg")||name.endsWith(".jpeg")))throw new IOException("PNG 또는 JPG 이미지를 선택하세요.");
        try(ImageInputStream stream=ImageIO.createImageInputStream(path.toFile())){
            if(stream==null)throw new IOException("이미지를 열 수 없습니다.");
            Iterator<ImageReader> readers=ImageIO.getImageReaders(stream);if(!readers.hasNext())throw new IOException("손상되었거나 지원하지 않는 이미지입니다.");
            ImageReader reader=readers.next();
            try{
                String format=reader.getFormatName().toLowerCase(Locale.ROOT);
                if(!(format.equals("png")||format.equals("jpeg")||format.equals("jpg")))throw new IOException("PNG 또는 JPG 형식의 이미지가 아닙니다.");
                reader.setInput(stream,true,true);int w=reader.getWidth(0),h=reader.getHeight(0);
                if(w<=0||h<=0||(long)w*h>40_000_000)throw new IOException("4천만 화소 이하 이미지를 선택하세요.");
                int sample=Math.max(1,(Math.max(w,h)+2399)/2400);ImageReadParam param=reader.getDefaultReadParam();param.setSourceSubsampling(sample,sample,0,0);
                BufferedImage image=reader.read(0,param);if(image==null)throw new IOException("이미지 내용이 없습니다.");return image;
            }finally{reader.dispose();}
        }
    }
    static final class ReceiptView extends JPanel{
        private static final long serialVersionUID=1L;
        private BufferedImage image;
        ReceiptView(){setBackground(new Color(245,247,251));setPreferredSize(new Dimension(320,340));}
        void setImage(BufferedImage image){this.image=image;repaint();}
        @Override protected void paintComponent(Graphics graphics){
            super.paintComponent(graphics);Graphics2D g=(Graphics2D)graphics.create();
            if(image==null){g.setColor(Color.GRAY);g.drawString("원본 영수증 미리보기",15,30);}
            else{
                double factor=Math.min((getWidth()-12.0)/image.getWidth(),(getHeight()-12.0)/image.getHeight());factor=Math.min(1,Math.max(.01,factor));
                int w=(int)(image.getWidth()*factor),h=(int)(image.getHeight()*factor);g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.drawImage(image,(getWidth()-w)/2,(getHeight()-h)/2,w,h,null);
            }g.dispose();
        }
    }

    /** 매칭 품목의 분류를 그대로 묶어 표시하므로 팀원 C의 카테고리 이름을 강제하지 않습니다. */
    static final class Pie extends JPanel {
        private static final long serialVersionUID = 1L;
        private Map<String,Long> totals=new TreeMap<>();
        private static final Color[] COLORS={new Color(64,101,225),new Color(139,100,207),new Color(34,158,149),new Color(214,161,48),new Color(211,110,91),new Color(108,128,150)};
        Pie(){setBackground(Color.WHITE);}
        void setTotals(Map<String,Long> values){totals=new TreeMap<>(values);repaint();}
        @Override protected void paintComponent(Graphics graphics){
            super.paintComponent(graphics);Graphics2D g=(Graphics2D)graphics.create();g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
            long sum=0;for(long n:totals.values())sum=Math.addExact(sum,n);
            if(sum==0){g.setColor(Color.GRAY);g.drawString("매칭된 품목 없음",10,45);g.dispose();return;}
            int size=Math.min(105,Math.min(getHeight()-20,Math.max(50,getWidth()/2))),x=2,y=15;
            double start=90;int i=0;
            for(Map.Entry<String,Long> e:totals.entrySet()){
                double angle=360.0*e.getValue()/sum;g.setColor(COLORS[i++%COLORS.length]);
                g.fill(new java.awt.geom.Arc2D.Double(x,y,size,size,start,-angle,java.awt.geom.Arc2D.PIE));start-=angle;
            }
            int colX=size+12,line=20;i=0;g.setFont(new Font("Dialog",Font.PLAIN,11));
            for(Map.Entry<String,Long> e:totals.entrySet()){
                g.setColor(COLORS[i++%COLORS.length]);g.fillRect(colX,line-8,7,7);g.setColor(INK);
                String label=e.getKey()+" "+String.format(Locale.KOREA,"%.1f%%",e.getValue()*100.0/sum);
                while(g.getFontMetrics().stringWidth(label)>getWidth()-colX-15&&label.length()>2)label=label.substring(0,label.length()-2)+"…";
                g.drawString(label,colX+11,line);line+=23;
                if(line>getHeight()-8&&i<totals.size()){g.drawString("나머지는 구매 내역에서 확인",3,getHeight()-3);break;}
            }g.dispose();
        }
    }
    private static String safeMessage(Throwable e){return e.getMessage()==null?e.getClass().getSimpleName():e.getMessage();}
    private static String money(long n){return String.format(Locale.KOREA,"%,d원",n);}
    private static JLabel label(String text,int size){JLabel l=new JLabel(text);l.putClientProperty("html.disable",true);l.setForeground(INK);l.setFont(new Font("Dialog",Font.PLAIN,size));return l;}
    private static JButton button(String text){JButton b=new JButton(text);b.setBackground(Color.WHITE);b.setForeground(BLUE);b.setFocusPainted(false);return b;}
    private static JPanel white(LayoutManager layout){JPanel p=new JPanel(layout);p.setBackground(Color.WHITE);return p;}
    private static JTextArea area(){JTextArea t=new JTextArea();t.setEditable(false);t.setLineWrap(true);t.setWrapStyleWord(true);t.setFont(new Font("Dialog",Font.PLAIN,13));t.setBorder(BorderFactory.createEmptyBorder(16,16,16,16));return t;}
    private static JPanel stat(String heading,JLabel value,JLabel note){JPanel p=white(new BorderLayout(0,8));p.setBorder(BorderFactory.createEmptyBorder(17,14,17,10));p.add(label(heading,13),BorderLayout.NORTH);p.add(value,BorderLayout.CENTER);p.add(note,BorderLayout.SOUTH);return p;}
    private static DefaultTableModel model(String... columns){return new DefaultTableModel(columns,0){private static final long serialVersionUID=1L;@Override public boolean isCellEditable(int r,int c){return false;}@Override public Class<?> getColumnClass(int c){for(int r=0;r<getRowCount();r++)if(getValueAt(r,c)!=null)return getValueAt(r,c).getClass();return String.class;}};}
    private static JScrollPane scroll(JTable table){JScrollPane pane=new JScrollPane(table);pane.setColumnHeaderView(table.getTableHeader());return pane;}
    private static JTable table(DefaultTableModel model){
        JTable t=new JTable(model);t.setRowHeight(35);t.setFillsViewportHeight(true);t.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);t.setAutoCreateRowSorter(true);
        t.getTableHeader().setReorderingAllowed(false);t.getTableHeader().setPreferredSize(new Dimension(0,32));t.setGridColor(LINE);
        javax.swing.table.DefaultTableCellRenderer renderer=new javax.swing.table.DefaultTableCellRenderer(){
            private static final long serialVersionUID=1L;
            @Override public Component getTableCellRendererComponent(JTable table,Object value,boolean selected,boolean focused,int row,int column){
                super.getTableCellRendererComponent(table,value,selected,focused,row,column);
                putClientProperty("html.disable",true);setBorder(BorderFactory.createEmptyBorder(0,8,0,8));
                setToolTipText(value==null?null:value.toString());
                setHorizontalAlignment(value instanceof Number?SwingConstants.RIGHT:SwingConstants.LEFT);
                if(value instanceof Long)setText(money((Long)value));return this;
            }
        };
        t.setDefaultRenderer(Object.class,renderer);t.setDefaultRenderer(Long.class,renderer);t.setDefaultRenderer(Integer.class,renderer);return t;
    }
}
