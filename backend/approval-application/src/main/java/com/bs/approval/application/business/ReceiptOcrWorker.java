package com.bs.approval.application.business;

import com.bs.approval.domain.ocr.*;
import com.bs.approval.domain.travel.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** 数据库队列负责持久化；有界执行器只调度槽位，拿到槽位后才领取租约。 */
public final class ReceiptOcrWorker implements AutoCloseable {
    private final OcrStore jobs;
    private final OcrEngine engine;
    private final PrivateFiles files;
    private final ThreadPoolExecutor executor;
    private final int lease,maxAttempts;
    public ReceiptOcrWorker(OcrStore jobs,OcrEngine engine,PrivateFiles files,int threads,int queue,int lease,int maxAttempts) {
        if(threads<1 || threads>8 || queue<1 || queue>32 || lease<60 || maxAttempts<1 || maxAttempts>10) throw new IllegalArgumentException("Invalid OCR worker limits");
        this.jobs=jobs; this.engine=engine; this.files=files; this.lease=lease; this.maxAttempts=maxAttempts;
        var ids=new AtomicInteger();
        executor=new ThreadPoolExecutor(threads,threads,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(queue),r->{var t=new Thread(r,"receipt-ocr-"+ids.incrementAndGet()); t.setDaemon(true); return t;},new ThreadPoolExecutor.AbortPolicy());
    }
    public void poll() {
        for(int i=0;i<executor.getCorePoolSize();i++) try { executor.execute(this::runOne); } catch(RejectedExecutionException full) { break; }
    }
    /** 便于运维单轮执行与故障测试；远程识别期间不持有数据库事务。 */
    public void runOne() {
        final java.util.Optional<OcrStore.Claim> next;
        try { next=jobs.claim(lease,maxAttempts); } catch(RuntimeException unavailable) { return; }
        if(next.isEmpty()) return;
        var claim=next.get();
        try {
            byte[] bytes=files.read(claim.attachmentId());
            if(!Digests.sha256(bytes).equals(claim.sha256())) throw new OcrEngine.Failure("CONTENT_CHANGED",true);
            jobs.complete(claim,engine.recognize(claim.contentType(),bytes));
        } catch(OcrEngine.Failure failure) {
            fail(claim,failure.terminal(),failure.code());
        } catch(RuntimeException unavailable) {
            // 包括短暂存储/数据库故障；未能保存失败时由租约过期恢复，不记录票据正文。
            fail(claim,false,"DEPENDENCY_UNAVAILABLE");
        }
    }
    private void fail(OcrStore.Claim claim,boolean terminal,String code) {
        try { jobs.fail(claim,terminal || claim.attempt()>=maxAttempts,code,Math.min(300,10*claim.attempt())); }
        catch(RuntimeException unavailable) { /* lease recovery */ }
    }
    public int activeThreads() { return executor.getActiveCount(); }
    public int queuedTasks() { return executor.getQueue().size(); }
    @Override public void close() {
        executor.shutdown();
        try { if(!executor.awaitTermination(50,TimeUnit.SECONDS)) executor.shutdownNow(); }
        catch(InterruptedException interrupted) { executor.shutdownNow(); Thread.currentThread().interrupt(); }
    }
}
