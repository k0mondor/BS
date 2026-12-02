package com.bs.approval;

import com.bs.approval.application.business.ReceiptOcrWorker;
import com.bs.approval.domain.ocr.*;
import com.bs.approval.domain.travel.*;
import java.util.Optional;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReceiptOcrWorkerTest {
    @Test void queuedSlotsDoNotAcquireLeasesOrRunOnPollingThread() throws Exception {
        var jobs=mock(OcrStore.class); var files=mock(PrivateFiles.class);
        var claims=new AtomicInteger(); var started=new CountDownLatch(2); var release=new CountDownLatch(1);
        byte[] data={1,2,3}; when(files.read(anyString())).thenReturn(data);
        when(jobs.claim(90,3)).thenAnswer(call->{int n=claims.incrementAndGet(); return Optional.of(new OcrStore.Claim("job-"+n,"file",Digests.sha256(data),"image/png","token-"+n,1));});
        Thread caller=Thread.currentThread();
        OcrEngine engine=(mime,bytes)->{
            assertNotEquals(caller,Thread.currentThread()); started.countDown();
            try { if(!release.await(5,TimeUnit.SECONDS)) throw new AssertionError("engine never released"); }
            catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new OcrEngine.Failure("INTERRUPTED",false); }
            return new OcrStore.Recognition("test","text",false,null,null,null);
        };
        try(var worker=new ReceiptOcrWorker(jobs,engine,files,2,2,90,3)) {
            worker.poll(); assertTrue(started.await(2,TimeUnit.SECONDS));
            for(int i=0;i<10;i++) worker.poll();
            assertEquals(2,claims.get()); assertEquals(2,worker.activeThreads()); assertEquals(2,worker.queuedTasks());
            release.countDown();
        } finally { release.countDown(); }
        assertEquals(4,claims.get()); verify(jobs,times(4)).complete(any(),any());
    }
}
