import java.util.HashMap;
import java.util.Map;

public final class ReservationDemo {
    enum State { INTENT, RESERVED, CONFIRMED, ROLLED_BACK }
    record Request(String number, long userId, int quantity) {}
    static final class Reservation {
        final Request request;
        State state = State.INTENT;
        Reservation(Request request) { this.request = request; }
    }
    static final class Ledger {
        int redisAvailable = 10;
        int dbAvailable = 10;
        int dbLocked;
        final Map<String, Reservation> records = new HashMap<>();
        synchronized Reservation intent(Request request) {
            if (request.quantity() <= 0) throw new IllegalArgumentException("数量必须正数");
            Reservation old = records.get(request.number());
            if (old != null) {
                if (!old.request.equals(request)) throw new IllegalArgumentException("同一键不同请求");
                return old;
            }
            Reservation value = new Reservation(request);
            records.put(request.number(), value);
            return value;
        }
        synchronized void reserve(String number) {
            Reservation record = records.get(number);
            if (record.state != State.INTENT) return;
            int quantity = record.request.quantity();
            if (redisAvailable < quantity) throw new IllegalArgumentException("预扣不足");
            redisAvailable -= quantity;
            record.state = State.RESERVED;
        }
        synchronized void confirm(String number) {
            Reservation record = records.get(number);
            if (record.state == State.CONFIRMED) return;
            if (record.state != State.RESERVED) throw new IllegalStateException("非法确认");
            int quantity = record.request.quantity();
            if (dbAvailable < quantity) throw new IllegalArgumentException("DB 锁定不足");
            dbAvailable -= quantity;
            dbLocked += quantity;
            record.state = State.CONFIRMED;
        }
        synchronized void rollback(String number) {
            Reservation record = records.get(number);
            if (record.state == State.ROLLED_BACK) return;
            if (record.state != State.RESERVED) throw new IllegalStateException("已确认需走订单释放");
            redisAvailable += record.request.quantity();
            record.state = State.ROLLED_BACK;
        }
    }
    static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
    public static void main(String[] args) {
        Ledger ledger = new Ledger();
        Request first = new Request("R1", 1, 3);
        check(ledger.intent(first) == ledger.intent(first), "重复请求应复用事实");
        ledger.reserve("R1");
        ledger.reserve("R1");
        ledger.confirm("R1");
        ledger.confirm("R1");
        ledger.intent(new Request("R2", 2, 2));
        ledger.reserve("R2");
        ledger.rollback("R2");
        ledger.rollback("R2");
        boolean conflict = false;
        try { ledger.intent(new Request("R1", 9, 3)); }
        catch (IllegalArgumentException expected) { conflict = true; }
        check(conflict, "幂等键不能复用不同参数");
        check(ledger.redisAvailable == 7 && ledger.dbLocked == 3 && ledger.dbAvailable == 7, "重复动作或归属错误");
        System.out.println("PASS ReservationDemo: intent, fingerprint, replay, compensation");
    }
}
