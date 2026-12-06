package storage;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.YearMonth;
import service.SmallPaymentAnalyzer;
import service.SubscriptionAnalyzer;
import java.time.format.DateTimeFormatter;
import java.util.*;
import model.Payment;
import model.ReceiptItem;
import service.ImageReceiptAnalyzer;

/**
 * 분석 화면의 결제·품목·보고서·원본 영수증을 한 파일(.sems)로 보관합니다.
 * Java 기본 라이브러리만 사용합니다. 외부 데이터베이스/JDBC 설치가 필요하지 않습니다.
 * 파일 저장은 임시 파일을 쓴 다음 교체하므로 실패해도 이전 저장본을 유지합니다.
 */
public class AnalysisStore {
    private static final String MAGIC = "SMART-EXPENSE-ANALYSIS";
    private static final int VERSION = 3;
    private static final int MAX_PAYMENTS = 100_000;
    private static final int MAX_ITEMS_PER_PAYMENT = 2_000;
    private static final int MAX_IMAGES = 10_000;
    private static final int MAX_TOTAL_ITEMS = 500_000;
    private static final int MAX_STRING_BYTES = 4 * 1024 * 1024;
    private static final long MAX_IMAGE_BYTES = 20L * 1024 * 1024;
    private static final long MAX_FILE_BYTES = 512L * 1024 * 1024;

    /** 분석 자동 저장 위치. 최근 분석용 고정 파일은 생성하지 않습니다. */
    public static Path analysisDirectory() {
        return Paths.get(System.getProperty("user.home", "."), ".smart-expense");
    }

    /** 새로운 분석마다 '분석_2026-11-29_19-30.sems'와 같은 읽기 쉬운 이름으로 저장합니다. */
    public Path saveHistory(Snapshot data) throws IOException {
        Objects.requireNonNull(data, "data");
        Path folder = analysisDirectory();
        Files.createDirectories(folder);
        String prefix="기본 가계부".equals(data.sheetName)?"":data.sheetName.replaceAll("[\\\\/:*?\"<>|]","_")+"_";
        String baseName = prefix+"분석_" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm"));
        // 같은 분에 여러 번 분석하더라도 이전 파일을 덮어쓰지 않습니다.
        for (int n = 1; n <= 100_000; n++) {
            String fileName = baseName + (n == 1 ? "" : "_" + n) + ".sems";
            Path file = folder.resolve(fileName);
            try {
                Files.createFile(file); // CREATE_NEW 방식으로 이름 중복 방지
            } catch (FileAlreadyExistsException collision) {
                continue;
            }
            boolean completed = false;
            try {
                save(file, data);
                completed = true;
                return file;
            } finally {
                if (!completed) Files.deleteIfExists(file);
            }
        }
        throw new IOException("같은 시간에 생성된 분석 파일이 너무 많습니다.");
    }

    /**
     * 이전 버전의 고정 파일을 최초 실행 시 날짜별 이력 파일로 안전하게 이동합니다.
     * 파일 내용은 변경하지 않고, 새 이름이 이미 존재하면 번호를 붙입니다.
     * 원본이 없으면 아무 작업도 하지 않습니다.
     */
    public static Optional<Path> archiveLegacyRecentFile() throws IOException {
        Path directory = analysisDirectory();
        Path oldFile = directory.resolve("recent-analysis.sems");
        if (!Files.isRegularFile(oldFile)) return Optional.empty();
        LocalDateTime modified = LocalDateTime.ofInstant(
                Files.getLastModifiedTime(oldFile).toInstant(), java.time.ZoneId.systemDefault());
        String base = "분석_" + modified.format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm")) + "_이전";
        for (int i = 1; i <= 100_000; i++) {
            String name = base + (i == 1 ? "" : "_" + i) + ".sems";
            try {
                // 이름 충돌 때도 기존 저장본은 덮어쓰지 않습니다.
                return Optional.of(Files.move(oldFile, directory.resolve(name)));
            } catch (FileAlreadyExistsException e) {
                // 같은 이름이 이미 있으면 다른 이름으로 재시도합니다.
            }
        }
        throw new IOException("이전 분석 파일을 옮길 새 파일명을 만들지 못했습니다.");
    }

    /** 가장 최근 저장된 분석 파일을 찾습니다. 과거 recent-analysis.sems는 대상에서 제외합니다. */
    public static Optional<Path> latestSavedFile() throws IOException {
        Path folder = analysisDirectory();
        if (!Files.isDirectory(folder)) return Optional.empty();
        Path latest = null;
        java.nio.file.attribute.FileTime newest = null;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(folder, "*.sems")) {
            for (Path candidate : files) {
                if (!Files.isRegularFile(candidate) ||
                        candidate.getFileName().toString().equalsIgnoreCase("recent-analysis.sems")) continue;
                java.nio.file.attribute.FileTime modified = Files.getLastModifiedTime(candidate);
                if (latest == null || modified.compareTo(newest) > 0 ||
                        (modified.compareTo(newest) == 0 &&
                         candidate.getFileName().toString().compareTo(latest.getFileName().toString()) > 0)) {
                    latest = candidate;
                    newest = modified;
                }
            }
        }
        return Optional.ofNullable(latest);
    }

    public static final class Snapshot implements AutoCloseable {
        private Path restoredDirectory;
        /** load가 생성한 임시 사진만 정리합니다. 사용자의 원본 사진은 삭제하지 않습니다. */
        @Override public void close() throws IOException {
            if(restoredDirectory!=null){deleteRestoredDirectory(restoredDirectory);restoredDirectory=null;}
        }
        public final List<Payment> payments;
        public final Map<String, Path> receiptImages;
        public final Map<String, ImageReceiptAnalyzer.Result> imageResults;
        public final String sourceMode, csvPath, receiptDirectory, selectedMonth;
        public final String sheetName;
        public final Map<String,Long> monthlyBudgets;
        public final String smallReport, subscriptionReport, receiptAnalysisNotes;
        public final long threshold;
        public final int inputMode;
        public final boolean patternAnalysis;

        public Snapshot(List<Payment> payments, Map<String, Path> images,
                Map<String, ImageReceiptAnalyzer.Result> results,
                String sourceMode, String csvPath, String receiptDirectory, String selectedMonth,
                String smallReport, String subscriptionReport, String receiptAnalysisNotes,
                long threshold, int inputMode, boolean patternAnalysis) {
            this(payments,images,results,sourceMode,csvPath,receiptDirectory,selectedMonth,smallReport,
                subscriptionReport,receiptAnalysisNotes,threshold,inputMode,patternAnalysis,"기본 가계부");
        }
        public Snapshot(List<Payment> payments,Map<String,Path> images,Map<String,ImageReceiptAnalyzer.Result> results,
                String sourceMode,String csvPath,String receiptDirectory,String selectedMonth,
                String smallReport,String subscriptionReport,String receiptAnalysisNotes,
                long threshold,int inputMode,boolean patternAnalysis,String sheetName){
            this(payments,images,results,sourceMode,csvPath,receiptDirectory,selectedMonth,smallReport,
                subscriptionReport,receiptAnalysisNotes,threshold,inputMode,patternAnalysis,sheetName,Collections.emptyMap());
        }
        public Snapshot(List<Payment> payments,Map<String,Path> images,Map<String,ImageReceiptAnalyzer.Result> results,
                String sourceMode,String csvPath,String receiptDirectory,String selectedMonth,
                String smallReport,String subscriptionReport,String receiptAnalysisNotes,
                long threshold,int inputMode,boolean patternAnalysis,String sheetName,Map<String,Long> monthlyBudgets){
            this.monthlyBudgets=Collections.unmodifiableMap(new TreeMap<>(Objects.requireNonNull(monthlyBudgets)));
            this.sheetName=Objects.requireNonNull(sheetName);
            Objects.requireNonNull(payments, "payments");
            List<Payment> copied = new ArrayList<>();
            for (Payment original : payments) {
                Payment p=original.copyWithId(original.getTransactionId());
                copied.add(p);
            }
            this.payments = Collections.unmodifiableList(copied);
            this.receiptImages = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(images)));
            this.imageResults = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(results)));
            this.sourceMode = Objects.requireNonNull(sourceMode);
            this.csvPath = Objects.requireNonNull(csvPath);
            this.receiptDirectory = Objects.requireNonNull(receiptDirectory);
            this.selectedMonth = Objects.requireNonNull(selectedMonth);
            this.smallReport = Objects.requireNonNull(smallReport);
            this.subscriptionReport = Objects.requireNonNull(subscriptionReport);
            this.receiptAnalysisNotes = Objects.requireNonNull(receiptAnalysisNotes);
            this.threshold = threshold;
            this.inputMode = inputMode;
            this.patternAnalysis = patternAnalysis;
        }
    }

    public void save(Path file, Snapshot data) throws IOException {
        Objects.requireNonNull(file, "file");
        Objects.requireNonNull(data, "data");
        validate(data);
        Path target = file.toAbsolutePath().normalize();
        Path parent = target.getParent();
        if (parent == null) throw new IOException("저장할 폴더를 확인하세요.");
        Files.createDirectories(parent);
        Path temp = Files.createTempFile(parent, ".sems-write-", ".tmp");
        try {
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temp)))) {
                writeString(out, MAGIC);
                out.writeInt(VERSION);
                writeString(out, data.sourceMode);
                writeString(out, data.csvPath);
                writeString(out, data.receiptDirectory);
                writeString(out, data.selectedMonth);
                out.writeLong(data.threshold);
                out.writeInt(data.inputMode);
                out.writeBoolean(data.patternAnalysis);
                writeString(out, data.smallReport);
                writeString(out, data.subscriptionReport);
                writeString(out, data.receiptAnalysisNotes);

                if (data.payments.size() > MAX_PAYMENTS) throw new IOException("저장 가능한 결제 건수를 초과했습니다.");
                out.writeInt(data.payments.size());
                Set<String> ids = new HashSet<>();
                int totalItems = 0;
                for (Payment p : data.payments) {
                    if(!ids.add(p.getTransactionId()))throw new IOException("중복 결제번호입니다: "+p.getTransactionId());
                    writeString(out, p.getTransactionId());
                    writeString(out, p.getDateTime().toString());
                    writeString(out, p.getMerchant());
                    out.writeLong(p.getTotalAmount());
                    out.writeBoolean(p.isMatched());
                    if (p.getItems().size() > MAX_ITEMS_PER_PAYMENT) throw new IOException("품목 개수가 너무 많습니다.");
                    totalItems += p.getItems().size();
                    if (totalItems > MAX_TOTAL_ITEMS) throw new IOException("전체 품목 수가 너무 많습니다.");
                    out.writeInt(p.getItems().size());
                    for (ReceiptItem item : p.getItems()) {
                        writeString(out, item.getItemName());
                        out.writeLong(item.getUnitPrice());
                        out.writeInt(item.getQuantity());
                        writeString(out, item.getCategory());
                    }
                    out.writeInt(p.getManualItems().size());
                    totalItems+=p.getManualItems().size();
                    if(totalItems>MAX_TOTAL_ITEMS)throw new IOException("전체 품목 수가 너무 많습니다.");
                    for(ReceiptItem item:p.getManualItems()){
                        writeString(out,item.getItemName());out.writeLong(item.getUnitPrice());
                        out.writeInt(item.getQuantity());writeString(out,item.getCategory());
                    }
                    writeString(out,p.getApprovalNumber());
                }

                // 사진을 파일 안에 포함하여 원본 사진/CSV 없이도 저장된 분석을 열 수 있습니다.
                List<Map.Entry<String, Path>> available = new ArrayList<>();
                for (Map.Entry<String, Path> entry : data.receiptImages.entrySet()) {
                    Path image = entry.getValue();
                    if (!ids.contains(entry.getKey()))throw new IOException("결제와 연결되지 않은 사진입니다: "+entry.getKey());
                    if(image==null||!Files.isRegularFile(image))throw new IOException("영수증 사진을 찾을 수 없습니다 ("+entry.getKey()+"). 사진을 다시 연결하거나 연결 해제 후 저장하세요. 기존 저장본은 유지됩니다.");
                    available.add(entry);
                }
                if (available.size() > MAX_IMAGES) throw new IOException("저장 가능한 사진 수를 초과했습니다.");
                long photoBytes=0;
                for(Map.Entry<String,Path> entry:available){
                    long size=Files.size(entry.getValue());
                    if(size<=0||size>MAX_IMAGE_BYTES)throw new IOException("사진 크기는 20MB 이하여야 합니다: "+entry.getKey());
                    photoBytes=Math.addExact(photoBytes,size);
                    if(photoBytes>MAX_FILE_BYTES)throw new IOException("전체 사진 크기가 저장 파일 제한(512MB)을 초과했습니다.");
                }
                out.writeInt(available.size());
                for (Map.Entry<String, Path> entry : available) {
                    Path image = entry.getValue();
                    long size = Files.size(image);
                    String ext = extension(image);
                    if (size <= 0 || size > MAX_IMAGE_BYTES) throw new IOException("사진 크기는 20MB 이하여야 합니다: " + image);
                    writeString(out, entry.getKey());
                    writeString(out, ext);
                    out.writeInt((int) size);
                    try (InputStream input = Files.newInputStream(image)) {
                        byte[] buffer = new byte[8192];
                        int n;
                        long copied = 0;
                        while ((n = input.read(buffer)) != -1) {
                            out.write(buffer, 0, n);
                            copied += n;
                        }
                        if (copied != size) throw new IOException("사진이 저장 중 변경되었습니다: " + image);
                    }
                }

                List<Map.Entry<String, ImageReceiptAnalyzer.Result>> results = new ArrayList<>();
                for (Map.Entry<String, ImageReceiptAnalyzer.Result> entry : data.imageResults.entrySet())
                    if (ids.contains(entry.getKey())) results.add(entry);
                out.writeInt(results.size());
                for (Map.Entry<String, ImageReceiptAnalyzer.Result> entry : results) {
                    writeString(out, entry.getKey());
                    writeString(out, entry.getValue().text);
                }
                writeString(out,data.sheetName);
                out.writeInt(data.monthlyBudgets.size());
                for(Map.Entry<String,Long> budget:data.monthlyBudgets.entrySet()){writeString(out,budget.getKey());out.writeLong(budget.getValue());}
            }
            if (Files.size(temp) > MAX_FILE_BYTES) throw new IOException("분석 저장 파일의 최대 크기(512MB)를 초과했습니다.");
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    public Snapshot load(Path file) throws IOException {
        Objects.requireNonNull(file, "file");
        Path source = file.toAbsolutePath().normalize();
        if (!Files.isRegularFile(source)) throw new IOException("저장된 분석 파일이 없습니다: " + source);
        if (Files.size(source) > MAX_FILE_BYTES) throw new IOException("분석 저장 파일이 너무 큽니다.");
        Path restoredImages = null;
        boolean completed=false;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(source)))) {
            if (!MAGIC.equals(readString(in))) throw new IOException("스마트 지출 관리 분석 파일(.sems)이 아닙니다.");
            int version=in.readInt();
            if(version<1||version>VERSION)throw new IOException("지원하지 않는 분석 저장 파일 버전입니다.");
            String mode = readString(in);
            String csv = readString(in);
            String receipts = readString(in);
            String selectedMonth = readString(in);
            long threshold = in.readLong();
            int inputMode = in.readInt();
            boolean pattern = in.readBoolean();
            String small = readString(in);
            String subscriptions = readString(in);
            String notes = readString(in);

            int count = checkedCount(in.readInt(), MAX_PAYMENTS, "결제 수");
            List<Payment> payments = new ArrayList<>();
            Map<String, Payment> byId = new HashMap<>();
            int totalItems = 0;
            for (int i = 0; i < count; i++) {
                String id = readString(in);
                LocalDateTime date = LocalDateTime.parse(readString(in));
                Payment p = new Payment(id, date, readString(in), in.readLong());
                boolean matched = in.readBoolean();
                int itemCount = checkedCount(in.readInt(), MAX_ITEMS_PER_PAYMENT, "품목 수");
                totalItems += itemCount;
                if (totalItems > MAX_TOTAL_ITEMS) throw new IOException("저장 파일의 전체 품목 수가 너무 많습니다.");
                List<ReceiptItem> items = new ArrayList<>();
                for (int j = 0; j < itemCount; j++) {
                    String name = readString(in);
                    long price = in.readLong();
                    int quantity = in.readInt();
                    items.add(new ReceiptItem(name, price, quantity, readString(in)));
                }
                if(version>=2){
                    int manualCount=checkedCount(in.readInt(),MAX_ITEMS_PER_PAYMENT,"직접 입력 품목 수");
                    totalItems+=manualCount;
                    if(totalItems>MAX_TOTAL_ITEMS)throw new IOException("전체 품목 수가 너무 많습니다.");
                    List<ReceiptItem> manual=new ArrayList<>();
                    for(int j=0;j<manualCount;j++)manual.add(new ReceiptItem(readString(in),in.readLong(),in.readInt(),readString(in)));
                    if(!manual.isEmpty()){
                        p=Payment.manual(id,date,p.getMerchant(),p.getTotalAmount(),manual);
                        if(!matched&&!sameItems(items,manual))throw new IOException("직접 입력 품목 정보가 손상되었습니다.");
                    }
                }
                if(version>=3)p.setApprovalNumber(readString(in));
                if(matched&&items.isEmpty()||!matched&&!p.isManualEntry()&&!items.isEmpty())throw new IOException("저장 파일의 매칭 정보가 손상되었습니다.");
                if (matched) p.attachItems(items);
                if(byId.putIfAbsent(id,p)!=null)throw new IOException("저장 파일에 중복 결제번호가 있습니다.");
                payments.add(p);
            }

            int imageCount = checkedCount(in.readInt(), MAX_IMAGES, "사진 수");
            Map<String, Path> images = new HashMap<>();
            if (imageCount > 0) {
                restoredImages = Files.createTempDirectory("smart-expense-restored-");
                restoredImages.toFile().deleteOnExit();
            }
            for (int i = 0; i < imageCount; i++) {
                String id = readString(in);
                String ext = readString(in);
                if (!byId.containsKey(id) || !Arrays.asList(".png", ".jpg", ".jpeg").contains(ext) || images.containsKey(id))
                    throw new IOException("저장 파일의 사진 정보가 올바르지 않습니다.");
                int length = in.readInt();
                if (length <= 0 || length > MAX_IMAGE_BYTES) throw new IOException("사진 데이터 길이가 올바르지 않습니다.");
                Path image = restoredImages.resolve("receipt-" + i + ext);
                try (OutputStream output = Files.newOutputStream(image, StandardOpenOption.CREATE_NEW)) {
                    byte[] buffer = new byte[8192];
                    int remaining = length;
                    while (remaining > 0) {
                        int n = in.read(buffer, 0, Math.min(buffer.length, remaining));
                        if (n < 0) throw new EOFException("영수증 이미지가 잘렸습니다.");
                        output.write(buffer, 0, n);
                        remaining -= n;
                    }
                }
                image.toFile().deleteOnExit();
                images.put(id, image);
            }
            int resultCount = checkedCount(in.readInt(), MAX_PAYMENTS, "사진 분석 수");
            Map<String, ImageReceiptAnalyzer.Result> imageResults = new HashMap<>();
            for (int i = 0; i < resultCount; i++) {
                String id = readString(in);
                Payment p = byId.get(id);
                if (p == null || !p.isMatched() || imageResults.containsKey(id))
                    throw new IOException("저장 파일의 사진 분석 정보가 올바르지 않습니다.");
                imageResults.put(id, new ImageReceiptAnalyzer.Result(readString(in), p.getItems()));
            }
            String sheetName=version>=2?readString(in):"기본 가계부";
            Map<String,Long> budgets=new TreeMap<>();
            if(version>=3){
                int budgetCount=checkedCount(in.readInt(),1200,"월별 예산 수");
                for(int i=0;i<budgetCount;i++){
                    String key=readString(in);long amount=in.readLong();
                    if(budgets.putIfAbsent(key,amount)!=null)throw new IOException("중복된 예산 월입니다.");
                }
            }
            if (in.read() != -1) throw new IOException("분석 저장 파일에 알 수 없는 추가 데이터가 있습니다.");
            Snapshot loaded=new Snapshot(payments, images, imageResults, mode, csv, receipts, selectedMonth,
                    small, subscriptions, notes, threshold, inputMode, pattern,sheetName,budgets);
            validate(loaded);
            loaded.restoredDirectory=restoredImages;
            completed=true;
            return loaded;
        } catch (RuntimeException e) {
            throw new IOException("분석 저장 파일을 읽을 수 없습니다: " + e.getMessage(), e);
        } catch (IOException e) {
            // 원본 파일을 덮어쓰지 않습니다. GUI는 로드 성공 시에만 기존 데이터를 교체합니다.
            throw e;
        } finally {
            if(!completed&&restoredImages!=null)deleteRestoredDirectory(restoredImages);
        }
    }

    /** 화면 변경 전에 설정·금액·분석 가능성을 검증합니다. */
    public static void validate(Snapshot data)throws IOException {
        try{
            validateSheetName(data.sheetName);
            if(data.monthlyBudgets.size()>1200)throw new IOException("월별 예산은 1,200개월 이하로 설정하세요.");
            for(Map.Entry<String,Long> entry:data.monthlyBudgets.entrySet()){
                if(!YearMonth.parse(entry.getKey()).toString().equals(entry.getKey())||entry.getValue()==null||entry.getValue()<0)
                    throw new IOException("예산 월은 YYYY-MM, 금액은 0 이상의 정수여야 합니다.");
            }
            if(data.threshold<0||data.threshold>1_000_000||data.inputMode<0||data.inputMode>2)
                throw new IOException("소액 기준은 0~1,000,000원, 입력 모드는 0~2여야 합니다.");
            if(!"전체 기간".equals(data.selectedMonth))YearMonth.parse(data.selectedMonth);
            if(data.payments.size()>MAX_PAYMENTS)throw new IOException("결제 수가 너무 많습니다.");
            Set<String> ids=new HashSet<>();Map<String,Payment> payments=new HashMap<>();
            long paymentTotal=0,itemTotal=0;int totalItems=0;
            for(Payment p:data.payments){
                if(!ids.add(p.getTransactionId()))throw new IOException("중복 결제번호입니다: "+p.getTransactionId());
                payments.put(p.getTransactionId(),p);
                paymentTotal=Math.addExact(paymentTotal,p.getTotalAmount());
                if(p.getItems().size()>MAX_ITEMS_PER_PAYMENT)throw new IOException("품목 수가 너무 많습니다.");
                totalItems=Math.addExact(totalItems,p.getItems().size());
                if(totalItems>MAX_TOTAL_ITEMS)throw new IOException("전체 품목 수가 너무 많습니다.");
                if(p.isMatched()&&p.getItems().isEmpty()||!p.isMatched()&&!p.isManualEntry()&&!p.getItems().isEmpty())throw new IOException("품목과 매칭 상태가 일치하지 않습니다.");
                if(p.getManualItems().size()>MAX_ITEMS_PER_PAYMENT)throw new IOException("직접 입력 품목 수가 너무 많습니다.");
                totalItems+=p.getManualItems().size();
                if(totalItems>MAX_TOTAL_ITEMS)throw new IOException("전체 품목 수가 너무 많습니다.");
                if(p.isManualEntry()&&!p.isMatched()&&!sameItems(p.getItems(),p.getManualItems()))throw new IOException("직접 입력 품목이 일치하지 않습니다.");
                for(ReceiptItem item:p.getItems())itemTotal=Math.addExact(itemTotal,item.getAmount());
            }
            if(data.receiptImages.size()>MAX_IMAGES)throw new IOException("사진 수가 너무 많습니다.");
            for(Map.Entry<String,Path> e:data.receiptImages.entrySet())
                if(!ids.contains(e.getKey())||e.getValue()==null)throw new IOException("사진 연결 정보가 올바르지 않습니다.");
            for(Map.Entry<String,ImageReceiptAnalyzer.Result> e:data.imageResults.entrySet()){
                Payment p=payments.get(e.getKey());
                if(p==null||!p.isMatched()||e.getValue()==null)throw new IOException("사진 분석 정보가 올바르지 않습니다.");
                List<ReceiptItem> items=e.getValue().items;
                if(items.size()!=p.getItems().size())throw new IOException("사진 분석 품목과 결제 품목이 다릅니다.");
                for(int i=0;i<items.size();i++){
                    ReceiptItem a=items.get(i),b=p.getItems().get(i);
                    if(!a.getItemName().equals(b.getItemName())||a.getUnitPrice()!=b.getUnitPrice()||a.getQuantity()!=b.getQuantity()||!a.getCategory().equals(b.getCategory()))
                        throw new IOException("사진 분석 품목과 결제 품목이 다릅니다.");
                }
            }
            if(data.patternAnalysis){
                new SmallPaymentAnalyzer(data.threshold).analyzePattern(data.payments);
                new SubscriptionAnalyzer().detectSubscriptions(data.payments);
            }
        }catch(RuntimeException e){throw new IOException("저장된 분석의 설정·금액을 확인하세요: "+e.getMessage(),e);}
    }

    public static String validateSheetName(String name)throws IOException{
        if(name==null||name.trim().isEmpty()||name.length()>40)throw new IOException("시트 이름을 1~40자로 입력하세요.");
        if(!name.equals(name.trim())||name.chars().anyMatch(c->Character.isISOControl(c)))throw new IOException("시트 이름의 앞뒤 공백과 줄바꿈을 제거하세요.");
        return name;
    }
    private static boolean sameItems(List<ReceiptItem> a,List<ReceiptItem> b){
        if(a.size()!=b.size())return false;
        for(int i=0;i<a.size();i++){
            ReceiptItem x=a.get(i),y=b.get(i);
            if(!x.getItemName().equals(y.getItemName())||x.getUnitPrice()!=y.getUnitPrice()||x.getQuantity()!=y.getQuantity()||!x.getCategory().equals(y.getCategory()))return false;
        }
        return true;
    }

    private static void deleteRestoredDirectory(Path directory)throws IOException{
        if(!Files.exists(directory))return;
        try(java.util.stream.Stream<Path> paths=Files.walk(directory)){
            for(Path p:paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new))Files.deleteIfExists(p);
        }
    }

    private static int checkedCount(int count, int limit, String what) throws IOException {
        if (count < 0 || count > limit) throw new IOException(what + " 값이 올바르지 않습니다.");
        return count;
    }

    private static String extension(Path path) throws IOException {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".png")) return ".png";
        if (name.endsWith(".jpeg")) return ".jpeg";
        if (name.endsWith(".jpg")) return ".jpg";
        throw new IOException("PNG/JPG 사진만 저장할 수 있습니다: " + path);
    }

    private static void writeString(DataOutputStream out, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_STRING_BYTES) throw new IOException("저장할 텍스트가 너무 깁니다.");
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static String readString(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > MAX_STRING_BYTES) throw new IOException("저장 파일의 텍스트 길이가 올바르지 않습니다.");
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
