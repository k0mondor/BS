package com.bs.approval.domain.outbox;

/** 接收方须以 delivery.id 去重；成功表示接收方已持久接受，不代表邮件已送达。 */
public interface EventTransport {
    void send(OutboxStore.Delivery delivery) throws DeliveryFailure, InterruptedException;

    final class DeliveryFailure extends Exception {
        private final boolean retryable;
        public DeliveryFailure(String code, boolean retryable) {
            super(code);
            this.retryable = retryable;
        }
        public boolean retryable() { return retryable; }
    }
}
