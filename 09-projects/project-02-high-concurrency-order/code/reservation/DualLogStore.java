package reservation;

import reservation.ReservationModels.*;

import static reservation.ReservationModels.keyOf;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;

/**
 * 双 Append-Only 日志存储：请求日志由协调者写，回执日志由模拟库存适配器写。
 * 两日志各自独立追加提交（无跨日志事务），通过同一 initId + epoch + SKU + 初始库存绑定。
 * 库存模型由同代完整回执日志推导：初始库存 − 成功回执数量之和。
 */
public final class DualLogStore {
    public static final String REQUEST_LOG = "request.log";
    public static final String RECEIPT_LOG = "receipt.log";

    private final Path dir;
    private final String initId;
    private final long epoch;
    private final String sku;
    private final int initialStock;

    private final Map<String, RequestRecord> requests = new LinkedHashMap<>();
    private final Map<String, ReceiptRecord> receipts = new LinkedHashMap<>();
    private final List<String> unknownKeys = new ArrayList<>();
    private boolean frozen;
    private long requestSeq;
    private long receiptSeq;

    /** 新建日志目录：要求目录尚不存在或为空目录，双方写 META 头。 */
    public static DualLogStore create(Path dir, String initId, long epoch, String sku, int initialStock) {
        if (initId == null || initId.isBlank()) throw new IllegalArgumentException("initId 不能为空");
        if (sku == null || sku.isBlank()) throw new IllegalArgumentException("sku 不能为空");
        if (initialStock < 0) throw new IllegalArgumentException("initialStock 不能为负");
        if (Files.exists(dir) && Files.exists(dir.resolve(REQUEST_LOG))) {
            throw new LogIntegrityException("日志已存在，拒绝覆盖初始化: " + dir);
        }
        if (Files.exists(dir) && Files.isDirectory(dir) && !isEmptyDirectory(dir)) {
            throw new LogIntegrityException("目录非空，拒绝在已有数据目录初始化日志: " + dir);
        }
        DualLogStore store = new DualLogStore(dir, initId, epoch, sku, initialStock);
        store.appendLine(REQUEST_LOG, store.metaLine());
        store.appendLine(RECEIPT_LOG, store.metaLine());
        return store;
    }

    /** 打开既有日志：不创建缺失文件；校验 META、校验和、跨日志一致性，并推导冻结/UNKNOWN。 */
    public static DualLogStore open(Path dir, String expectedInitId, long expectedEpoch) {
        Path requestFile = dir.resolve(REQUEST_LOG);
        Path receiptFile = dir.resolve(RECEIPT_LOG);
        if (!Files.exists(requestFile) || !Files.exists(receiptFile)) {
            throw new LogIntegrityException("日志文件缺失，拒绝启动: " + dir);
        }
        List<String> requestLines = readVerifiedLines(requestFile);
        List<String> receiptLines = readVerifiedLines(receiptFile);
        if (requestLines.isEmpty() || receiptLines.isEmpty()) {
            throw new LogIntegrityException("日志缺少 META 头: " + dir);
        }

        Meta reqMeta = parseMeta(requestLines.get(0), "请求日志");
        Meta rcpMeta = parseMeta(receiptLines.get(0), "回执日志");
        if (!reqMeta.equals(rcpMeta)) {
            throw new LogIntegrityException("双日志初始化不匹配: req=" + reqMeta + ", rcp=" + rcpMeta);
        }
        if (expectedInitId != null && !reqMeta.initId().equals(expectedInitId)) {
            throw new LogIntegrityException("初始化标识不匹配: " + reqMeta.initId());
        }
        if (expectedEpoch != reqMeta.epoch()) {
            throw new LogIntegrityException("epoch 不匹配，拒绝启动: 期望 " + expectedEpoch + "，日志 " + reqMeta.epoch());
        }

        DualLogStore store = new DualLogStore(dir, reqMeta.initId(), reqMeta.epoch(), reqMeta.sku(), reqMeta.stock());
        for (int i = 1; i < requestLines.size(); i++) store.replayRequestLine(requestLines.get(i));
        for (int i = 1; i < receiptLines.size(); i++) store.replayReceiptLine(receiptLines.get(i));
        store.verifyCrossLogConsistency();
        return store;
    }

    private static boolean isEmptyDirectory(Path dir) {
        try (var stream = Files.list(dir)) {
            return stream.findAny().isEmpty();
        } catch (IOException e) {
            throw new LogIntegrityException("读取目录失败: " + dir, e);
        }
    }

    private DualLogStore(Path dir, String initId, long epoch, String sku, int initialStock) {
        this.dir = dir;
        this.initId = initId;
        this.epoch = epoch;
        this.sku = sku;
        this.initialStock = initialStock;
    }

    public String initId() { return initId; }
    public long epoch() { return epoch; }
    public String sku() { return sku; }
    public boolean frozen() { return frozen; }
    public List<String> unknownKeys() { return List.copyOf(unknownKeys); }

    public boolean hasRequest(String userId, String requestId) {
        return requests.containsKey(keyOf(userId, requestId));
    }

    public RequestRecord request(String userId, String requestId) {
        return requests.get(keyOf(userId, requestId));
    }

    public ReceiptRecord receipt(String userId, String requestId) {
        return receipts.get(keyOf(userId, requestId));
    }

    /** 由同代完整回执日志推导的当前可用库存。 */
    public int available() {
        int deducted = 0;
        for (ReceiptRecord r : receipts.values()) {
            if (r.decision() == Decision.RESERVED) deducted += r.quantity();
        }
        return initialStock - deducted;
    }

    /** 处于 DISPATCHED 且有回执但尚未写终态的键（重启后需补写终态）。 */
    List<String> pendingTerminalKeys() {
        List<String> keys = new ArrayList<>();
        for (Map.Entry<String, RequestRecord> entry : requests.entrySet()) {
            RequestRecord req = entry.getValue();
            if (req.kind() == RequestKind.DISPATCHED && receipts.containsKey(entry.getKey())) {
                keys.add(entry.getKey());
            }
        }
        return keys;
    }

    /** 是否已处于 UNKNOWN（DISPATCHED 无回执）。 */
    public boolean isUnknown(String userId, String requestId) {
        return unknownKeys.contains(keyOf(userId, requestId));
    }

    // ---- 追加操作：独立提交（每次 append 后立即落盘并 force） ----

    RequestRecord appendRequest(RequestKind kind, String userId, String requestId, String sku, int quantity) {
        long seq = ++requestSeq;
        String payload = String.join("|", "REQ", String.valueOf(seq), kind.name(), esc(userId), esc(requestId), esc(sku), String.valueOf(quantity));
        appendLine(REQUEST_LOG, payload + "|" + crc(payload));
        RequestRecord record = new RequestRecord(seq, kind, userId, requestId, sku, quantity);
        requests.put(keyOf(userId, requestId), record);
        if (kind == RequestKind.DISPATCHED && !receipts.containsKey(keyOf(userId, requestId))) {
            // 派发后仍未收到回执：对外是 UNKNOWN，且暂停新增预扣
            if (!unknownKeys.contains(keyOf(userId, requestId))) unknownKeys.add(keyOf(userId, requestId));
            frozen = true;
        }
        return record;
    }

    ReceiptRecord appendReceipt(String userId, String requestId, String sku, int quantity, Decision decision) {
        long seq = ++receiptSeq;
        String payload = String.join("|", "RCP", String.valueOf(seq), esc(userId), esc(requestId), esc(sku),
                String.valueOf(quantity), String.valueOf(epoch), decision.name());
        appendLine(RECEIPT_LOG, payload + "|" + crc(payload));
        ReceiptRecord record = new ReceiptRecord(seq, userId, requestId, sku, quantity, epoch, decision);
        receipts.put(keyOf(userId, requestId), record);
        unknownKeys.remove(keyOf(userId, requestId));
        if (unknownKeys.isEmpty()) frozen = false;
        return record;
    }

    /** 补写终态后解除 UNKNOWN；若仍有其它 UNKNOWN 则冻结保持。 */
    void markResolved(String userId, String requestId) {
        unknownKeys.remove(keyOf(userId, requestId));
        if (unknownKeys.isEmpty()) frozen = false;
    }

    // ---- 读取与校验 ----

    private void replayRequestLine(String line) {
        String[] parts = splitAndVerify(line, "请求日志");
        if (parts.length != 7 || !"REQ".equals(parts[0])) throw new LogIntegrityException("请求日志记录格式非法: " + line);
        long seq;
        RequestKind kind;
        int qty;
        try {
            seq = Long.parseLong(parts[1]);
            kind = RequestKind.valueOf(parts[2]);
            qty = Integer.parseInt(parts[6]);
        } catch (RuntimeException e) {
            throw new LogIntegrityException("请求日志字段非法: " + line, e);
        }
        if (seq != requestSeq + 1) throw new LogIntegrityException("请求日志序号不连续: " + seq);
        requestSeq = seq;
        String userId = unesc(parts[3]);
        String requestId = unesc(parts[4]);
        String recordSku = unesc(parts[5]);
        if (!sku.equals(recordSku) && kind != RequestKind.INIT) {
            throw new LogIntegrityException("请求日志 SKU 不一致: " + line);
        }
        String key = keyOf(userId, requestId);
        RequestRecord prev = requests.get(key);
        if (prev != null) {
            if (!prev.sku().equals(recordSku) || prev.quantity() != qty) {
                throw new LogIntegrityException("同一请求在同一日志出现不同参数: " + key);
            }
            if (prev.kind() == kind) {
                throw new LogIntegrityException("同一请求出现重复状态记录: " + key + " / " + kind);
            }
        }
        requests.put(key, new RequestRecord(seq, kind, userId, requestId, recordSku, qty));
        if (kind == RequestKind.DISPATCHED) {
            if (!unknownKeys.contains(key)) unknownKeys.add(key);
        }
        if (kind == RequestKind.RESERVED || kind == RequestKind.SOLD_OUT) {
            unknownKeys.remove(key);
        }
    }

    private void replayReceiptLine(String line) {
        String[] parts = splitAndVerify(line, "回执日志");
        if (parts.length != 8 || !"RCP".equals(parts[0])) throw new LogIntegrityException("回执日志记录格式非法: " + line);
        long seq;
        int qty;
        long recordEpoch;
        Decision decision;
        try {
            seq = Long.parseLong(parts[1]);
            qty = Integer.parseInt(parts[5]);
            recordEpoch = Long.parseLong(parts[6]);
            decision = Decision.valueOf(parts[7]);
        } catch (RuntimeException e) {
            throw new LogIntegrityException("回执日志字段非法: " + line, e);
        }
        if (seq != receiptSeq + 1) throw new LogIntegrityException("回执日志序号不连续: " + seq);
        if (recordEpoch != epoch) throw new LogIntegrityException("回执 epoch 与初始化不一致: " + recordEpoch);
        receiptSeq = seq;
        String userId = unesc(parts[2]);
        String requestId = unesc(parts[3]);
        String recordSku = unesc(parts[4]);
        String key = keyOf(userId, requestId);
        if (receipts.containsKey(key)) throw new LogIntegrityException("同一请求出现重复回执: " + key);
        receipts.put(key, new ReceiptRecord(seq, userId, requestId, recordSku, qty, recordEpoch, decision));
        unknownKeys.remove(key);
    }

    /** 跨日志一致性：终态必须有匹配回执；回执必须对应已派发请求；不匹配则拒绝启动。 */
    private void verifyCrossLogConsistency() {
        for (Map.Entry<String, RequestRecord> entry : requests.entrySet()) {
            RequestRecord req = entry.getValue();
            ReceiptRecord rcp = receipts.get(entry.getKey());
            boolean terminal = req.kind() == RequestKind.RESERVED || req.kind() == RequestKind.SOLD_OUT;
            if (terminal) {
                if (rcp == null) throw new LogIntegrityException("终态请求找不到对应回执: " + entry.getKey());
                Decision expected = req.kind() == RequestKind.RESERVED ? Decision.RESERVED : Decision.SOLD_OUT;
                if (rcp.decision() != expected || rcp.quantity() != req.quantity() || !rcp.sku().equals(req.sku())) {
                    throw new LogIntegrityException("终态与回执不一致: " + entry.getKey());
                }
            }
        }
        for (Map.Entry<String, ReceiptRecord> entry : receipts.entrySet()) {
            ReceiptRecord rcp = entry.getValue();
            RequestRecord req = requests.get(entry.getKey());
            if (req == null) throw new LogIntegrityException("回执找不到对应请求: " + entry.getKey());
            boolean dispatched = req.kind() == RequestKind.DISPATCHED
                    || req.kind() == RequestKind.RESERVED || req.kind() == RequestKind.SOLD_OUT;
            if (!dispatched) throw new LogIntegrityException("回执早于派发记录（不一致）: " + entry.getKey());
            if (rcp.quantity() != req.quantity() || !rcp.sku().equals(req.sku())) {
                throw new LogIntegrityException("回执参数与请求不一致: " + entry.getKey());
            }
        }
        if (!unknownKeys.isEmpty()) frozen = true;
    }

    // ---- 文件读写 ----

    private String metaLine() {
        String payload = String.join("|", "META", esc(initId), String.valueOf(epoch), esc(sku), String.valueOf(initialStock));
        return payload + "|" + crc(payload);
    }

    private record Meta(String initId, long epoch, String sku, int stock) {}

    private static Meta parseMeta(String line, String which) {
        String[] parts = splitAndVerify(line, which);
        if (parts.length != 5 || !"META".equals(parts[0])) throw new LogIntegrityException(which + " META 格式非法");
        try {
            return new Meta(unesc(parts[1]), Long.parseLong(parts[2]), unesc(parts[3]), Integer.parseInt(parts[4]));
        } catch (RuntimeException e) {
            throw new LogIntegrityException(which + " META 字段非法", e);
        }
    }

    /** 按行读取并校验：文件末尾缺少换行视为截断；每行校验和必须匹配。 */
    private static List<String> readVerifiedLines(Path file) {
        byte[] bytes;
        try { bytes = Files.readAllBytes(file); }
        catch (IOException e) { throw new LogIntegrityException("读取日志失败: " + file, e); }
        if (bytes.length == 0) throw new LogIntegrityException("日志文件为空: " + file);
        if (bytes[bytes.length - 1] != '\n') throw new LogIntegrityException("日志末尾记录截断: " + file);
        String text = new String(bytes, StandardCharsets.UTF_8);
        String[] rawLines = text.split("\n", -1);
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < rawLines.length - 1; i++) { // 最后一项是末尾换行后的空串
            String line = rawLines[i];
            if (line.isEmpty()) throw new LogIntegrityException("日志包含空行: " + file);
            lines.add(line);
        }
        return lines;
    }

    /** 拆分并验证末列 CRC32；不符视为记录损坏。 */
    private static String[] splitAndVerify(String line, String which) {
        int idx = line.lastIndexOf('|');
        if (idx <= 0) throw new LogIntegrityException(which + " 记录缺少校验和");
        String payload = line.substring(0, idx);
        String expected = line.substring(idx + 1);
        if (!crc(payload).equals(expected)) throw new LogIntegrityException(which + " 校验和不匹配（记录损坏）");
        return payload.split("\\|", -1);
    }

    private void appendLine(String fileName, String line) {
        Path file = dir.resolve(fileName);
        byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
        try {
            if (dir != null) Files.createDirectories(dir);
            try (FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(false);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("日志追加失败: " + file, e);
        }
    }

    private static String crc(String payload) {
        CRC32 crc = new CRC32();
        crc.update(payload.getBytes(StandardCharsets.UTF_8));
        return Long.toHexString(crc.getValue());
    }

    /** 字段内不允许出现分隔符与换行，避免破坏行结构。 */
    private static String esc(String value) {
        if (value == null) throw new IllegalArgumentException("字段不能为 null");
        if (value.contains("|") || value.contains("\n") || value.contains("\r")) {
            throw new IllegalArgumentException("字段不能包含分隔符或换行: " + value);
        }
        return value;
    }

    private static String unesc(String value) { return value; }

    public static void main(String[] args) throws IOException {
        Path temp = Files.createTempDirectory("p2-duallog-");
        try {
            Path dir = temp.resolve("data");
            DualLogStore store = create(dir, "init-self", 5L, "sku-self", 6);
            if (store.available() != 6) throw new AssertionError("初始库存应为 6");
            store.appendRequest(RequestKind.INIT, "u1", "r1", "sku-self", 2);
            store.appendRequest(RequestKind.DISPATCHED, "u1", "r1", "sku-self", 2);
            if (!store.frozen()) throw new AssertionError("DISPATCHED 无回执应冻结");
            store.appendReceipt("u1", "r1", "sku-self", 2, Decision.RESERVED);
            if (store.available() != 4) throw new AssertionError("回执推导库存应为 4");
            if (store.frozen()) throw new AssertionError("有回执后应解除冻结");
            DualLogStore reopened = open(dir, "init-self", 5L);
            if (reopened.available() != 4) throw new AssertionError("重开后库存应为 4");
            if (reopened.request("u1", "r1").kind() != RequestKind.DISPATCHED) {
                throw new AssertionError("重开后应保留 DISPATCHED 待补终态");
            }
            System.out.println("PASS reservation.DualLogStore: append, crc, replay, derived stock, frozen flag");
        } finally {
            Files.walk(temp).sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        }
    }
}
