package com.bs.approval.infrastructure.ocr;

import com.bs.approval.domain.business.BusinessRules;
import com.bs.approval.domain.ocr.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.Flow;

/** 固定私有网关；用户不能提供 URL，禁止重定向；响应体和总耗时均有界。 */
public final class HttpOcrEngine implements OcrEngine,AutoCloseable {
    private final ObjectMapper json;
    private final HttpClient client;
    private final URI endpoint;
    private final String token;
    private final Duration timeout;
    public HttpOcrEngine(ObjectMapper json,URI endpoint,String token,Duration timeout,boolean allowLocalHttp) {
        boolean local=allowLocalHttp && "http".equals(endpoint.getScheme()) && Set.of("localhost","127.0.0.1").contains(endpoint.getHost()==null?"":endpoint.getHost());
        if((!"https".equals(endpoint.getScheme()) && !local) || endpoint.getHost()==null || endpoint.getUserInfo()!=null || endpoint.getQuery()!=null || endpoint.getFragment()!=null
                || token==null || token.length()<24 || token.length()>4096 || token.chars().anyMatch(c->c<33 || c>126)
                || timeout.toSeconds()<1 || timeout.toSeconds()>45) throw new IllegalArgumentException("Invalid private OCR endpoint configuration");
        this.json=json; this.endpoint=endpoint; this.token=token; this.timeout=timeout;
        client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
    }
    public OcrStore.Recognition recognize(String mime,byte[] content) {
        if(content.length<1 || content.length>10_485_760 || !Set.of("image/png","image/jpeg","application/pdf").contains(mime)) throw new Failure("INVALID_FILE",true);
        CompletableFuture<HttpResponse<byte[]>> pending=null;
        try {
            byte[] body=json.writeValueAsBytes(Map.of("contentType",mime,"contentBase64",Base64.getEncoder().encodeToString(content)));
            var request=HttpRequest.newBuilder(endpoint).timeout(timeout).header("Content-Type","application/json").header("Authorization","Bearer "+token).POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
            pending=client.sendAsync(request,ignored->new LimitedBody());
            var response=pending.get(timeout.toMillis(),TimeUnit.MILLISECONDS);
            int status=response.statusCode();
            if(status!=200) throw new Failure("HTTP_"+status,!(status==408 || status==429 || status>=500));
            var tree=json.readTree(response.body());
            if(tree==null || !tree.isObject() || (tree.hasNonNull("amountCents") && (!tree.get("amountCents").isIntegralNumber() || !tree.get("amountCents").canConvertToLong()))) throw new Failure("INVALID_RESULT",true);
            var result=json.treeToValue(tree,OcrStore.Recognition.class);
            if(result.provider()==null || result.provider().isBlank() || result.provider().length()>40 || result.rawText()==null || result.rawText().length()>16000
                    || (result.receiptNumber()!=null && result.receiptNumber().length()>100)) throw new Failure("INVALID_RESULT",true);
            BusinessRules.money(result.amountCents(),true); BusinessRules.date(result.occurredOn());
            return result;
        } catch(Failure failure) { throw failure; }
        catch(TimeoutException timeout) { throw new Failure("OCR_TIMEOUT",false); }
        catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new Failure("INTERRUPTED",false); }
        catch(ExecutionException unavailable) { throw new Failure("NETWORK_ERROR",false); }
        catch(java.io.IOException | IllegalArgumentException | com.bs.approval.domain.travel.TravelFailure invalid) { throw new Failure("INVALID_RESULT",true); }
        finally { if(pending!=null && !pending.isDone()) pending.cancel(true); }
    }
    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> delegate=HttpResponse.BodySubscribers.ofByteArray();
        private Flow.Subscription subscription;
        private int size;
        public CompletionStage<byte[]> getBody() { return delegate.getBody(); }
        public void onSubscribe(Flow.Subscription value) { subscription=value; delegate.onSubscribe(value); }
        public void onNext(List<ByteBuffer> data) {
            for(var buffer:data) size+=buffer.remaining();
            if(size>65536) { subscription.cancel(); delegate.onError(new java.io.IOException("OCR response too large")); }
            else delegate.onNext(data);
        }
        public void onError(Throwable failure) { delegate.onError(failure); }
        public void onComplete() { delegate.onComplete(); }
    }
    public void close() { client.shutdownNow(); }
}
