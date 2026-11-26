package com.ruoyi.kangaroo.support;

import java.util.Map;
import java.util.concurrent.*;
import javax.annotation.PreDestroy;
import org.slf4j.*;
import org.springframework.stereotype.Component;

@Component
public class WxKfInbox {
    private static final Logger LOG=LoggerFactory.getLogger(WxKfInbox.class);
    private final WxKfStore store;
    private final WxKfMedia media;
    private final ExecutorService messages=workers("wx-kf-inbox",1,2048);
    private final ExecutorService images=workers("wx-kf-images",2,256);
    public WxKfInbox(WxKfStore store,WxKfMedia media) { this.store=store; this.media=media; }

    private static ExecutorService workers(String name,int threads,int capacity) {
        return new ThreadPoolExecutor(threads,threads,0L,TimeUnit.SECONDS,new ArrayBlockingQueue<>(capacity),
                r -> { Thread t=new Thread(r,name); t.setDaemon(true); return t; },new ThreadPoolExecutor.AbortPolicy());
    }
    static void logFailure(String step,Exception e) {
        LOG.error("微信客服副本处理失败 step={} type={}",step,e.getClass().getSimpleName());
    }
    void submit(Map<String,String> fields) {
        messages.execute(() -> {
            try {
                Long id=store.receive(fields);
                if (id!=null && "image".equals(fields.get("MsgType"))) {
                    images.execute(() -> {
                        try { store.image(id,media.download(fields.get("MediaId"))); }
                        catch(Exception e) { logFailure("download",e); }
                    });
                }
            } catch(Exception e) { logFailure("store",e); }
        });
    }
    @PreDestroy public void close() throws InterruptedException {
        messages.shutdown(); messages.awaitTermination(5,TimeUnit.SECONDS);
        images.shutdown(); images.awaitTermination(5,TimeUnit.SECONDS);
    }
}
