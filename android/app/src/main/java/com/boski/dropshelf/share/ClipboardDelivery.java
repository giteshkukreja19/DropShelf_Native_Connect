package com.boski.dropshelf.share;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;

/** One foreground/background reader; acknowledge only after an accepted clipboard write. */
final class ClipboardDelivery {
    interface Request { JSONObject call(String method,String path,JSONObject body) throws Exception; }
    private static final AtomicBoolean busy=new AtomicBoolean();
    private static String lastKey=""; // worker-owned under busy; no clipboard text retained
    static void poll(Context c, String identity, boolean reliable, BooleanSupplier eligible, Request req) throws Exception {
        if(identity.isEmpty() || !eligible.getAsBoolean() || !busy.compareAndSet(false,true))return;
        try {
            if(!eligible.getAsBoolean())return;
            JSONObject clip=reliable?req.call("POST","/v1/clipboard-read",new JSONObject()):req.call("GET","/v1/clipboard",null);
            String id=clip.optString("id",""),text=clip.optString("text","");
            if(!id.matches("[a-f0-9]{32}")||!ClipboardSync.allowed(text)||!eligible.getAsBoolean())return;
            String key=identity+":"+id;
            if(!key.equals(lastKey)){
                FutureTask<Boolean> write=new FutureTask<>(()->eligible.getAsBoolean()&&ClipboardSync.apply(c,text));
                if(!new Handler(Looper.getMainLooper()).post(write))return;
                boolean applied;
                try{applied=write.get(2,TimeUnit.SECONDS);}finally{write.cancel(false);}
                if(!applied)return;
                lastKey=key;
            }
            if(reliable&&eligible.getAsBoolean())req.call("POST","/v1/clipboard-read",new JSONObject().put("ack",id));
        }finally{busy.set(false);}
    }
}
