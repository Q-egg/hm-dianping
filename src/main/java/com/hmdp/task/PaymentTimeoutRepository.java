package com.hmdp.task;

import com.hmdp.mq.PaymentTimeoutMessage;
import lombok.RequiredArgsConstructor;
import lombok.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
@RequiredArgsConstructor
public class PaymentTimeoutRepository {
    private final JdbcTemplate jdbc;

    @Value
    public static class Check {
        PaymentTimeoutMessage message;
        long deliverAt;
    }

    @Value
    public static class Window {
        long acceptedAt;
        long expiresAt;
        long databaseNow;
    }

    public void insert(Check check, long acceptedAt, long expiresAt) {
        PaymentTimeoutMessage m = check.getMessage();
        jdbc.update("INSERT INTO tb_payment_timeout (business, order_id, accepted_at, expires_at, revision, deliver_at, retry_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, NOW(3) + INTERVAL 30 SECOND)",
                m.getBusiness(), m.getOrderId(), acceptedAt, expiresAt, m.getRevision(), check.getDeliverAt());
    }

    public Window lockCurrent(PaymentTimeoutMessage m) {
        List<Window> rows = jdbc.query("SELECT accepted_at, expires_at, UNIX_TIMESTAMP(NOW(3))*1000 AS db_now"
                        + " FROM tb_payment_timeout WHERE business=? AND order_id=? AND revision=? FOR UPDATE",
                (rs, row) -> new Window(rs.getLong("accepted_at"), rs.getLong("expires_at"), rs.getLong("db_now")),
                m.getBusiness(), m.getOrderId(), m.getRevision());
        return rows.isEmpty() ? null : rows.get(0);
    }

    public void advance(Check check) {
        PaymentTimeoutMessage m = check.getMessage();
        jdbc.update("UPDATE tb_payment_timeout SET revision=?, deliver_at=?, retry_at=NOW(3) + INTERVAL 30 SECOND"
                        + " WHERE business=? AND order_id=?", m.getRevision(), check.getDeliverAt(), m.getBusiness(), m.getOrderId());
    }

    public void finish(PaymentTimeoutMessage m) {
        jdbc.update("DELETE FROM tb_payment_timeout WHERE business=? AND order_id=? AND revision=?",
                m.getBusiness(), m.getOrderId(), m.getRevision());
    }

    // 确认只清掉本轮的补发时间。检查状态一直保存到消费完成，以识别重复投递。
    public void confirmed(PaymentTimeoutMessage m) {
        jdbc.update("UPDATE tb_payment_timeout SET retry_at=NULL WHERE business=? AND order_id=? AND revision=?",
                m.getBusiness(), m.getOrderId(), m.getRevision());
    }

    public List<Check> unconfirmed() {
        return jdbc.query("SELECT business, order_id, revision, deliver_at FROM tb_payment_timeout"
                        + " WHERE retry_at<=NOW(3) ORDER BY retry_at LIMIT 50",
                (rs, row) -> new Check(new PaymentTimeoutMessage(rs.getString("business"), rs.getLong("order_id"),
                        rs.getLong("revision")), rs.getLong("deliver_at")));
    }

    public boolean claim(PaymentTimeoutMessage m) {
        return jdbc.update("UPDATE tb_payment_timeout SET retry_at=NOW(3) + INTERVAL 30 SECOND"
                        + " WHERE business=? AND order_id=? AND revision=? AND retry_at<=NOW(3)",
                m.getBusiness(), m.getOrderId(), m.getRevision()) == 1;
    }
}
