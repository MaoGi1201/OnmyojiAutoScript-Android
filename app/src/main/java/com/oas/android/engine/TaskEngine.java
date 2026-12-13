package com.oas.android.engine;

import android.content.Context;
import com.chaquo.python.*;
import com.chaquo.python.android.AndroidPlatform;
import org.json.*;
import java.io.*;
import java.security.MessageDigest;
import java.util.zip.*;

/** Installs only the audited source pack in app-private storage, never a user's desktop config. */
public final class TaskEngine {
    private TaskEngine(){}
    public static synchronized PyObject initialize(Context context,PythonHost host)throws Exception{
        File root=ensureRuntime(context);
        if(!Python.isStarted())Python.start(new AndroidPlatform(context.getApplicationContext()));
        PyObject module=Python.getInstance().getModule("android_oas.bootstrap");
        module.callAttr("initialize",root.getAbsolutePath(),host);return module;
    }
    /**
     * Extracts/refreshes the audited source pack without touching the engine.
     * The Java vision stack uses this to reach the RapidOCR models before any script runs.
     */
    /**
     * Extracts the runtime once for the whole app, not once per process.
     *
     * :config, :script and :vision all call this, and a fresh install makes all
     * three want to unpack the same zip at the same time. The synchronized method
     * only orders threads inside one process, so the unpack itself is guarded by a
     * file lock every process shares.
     */
    public static File ensureRuntime(Context context)throws Exception{
        File lockFile=new File(context.getFilesDir(),"oas-engine.lock");
        try(java.io.RandomAccessFile handle=new java.io.RandomAccessFile(lockFile,"rw");
            java.nio.channels.FileChannel channel=handle.getChannel();
            java.nio.channels.FileLock lock=acquire(channel)){
            return ensureLocked(context);
        }
    }
    private static java.nio.channels.FileLock acquire(java.nio.channels.FileChannel channel)throws Exception{
        long deadline=System.currentTimeMillis()+180000L;
        while(true){
            java.nio.channels.FileLock lock=channel.tryLock();
            if(lock!=null)return lock;
            if(System.currentTimeMillis()>deadline)throw new IllegalStateException("等待运行时解包超时");
            Thread.sleep(200);
        }
    }
    private static File ensureLocked(Context context)throws Exception{
        File root=new File(context.getFilesDir(),"oas-engine");
        JSONObject manifest;
        try(InputStream input=context.getAssets().open("runtime/manifest.json")){manifest=new JSONObject(read(input));}
        String digest=manifest.getString("archiveSha256");File marker=new File(root,".source-sha256");
        File hotMarker=new File(root,".hot-update.json");
        boolean installed=false;
        if(hotMarker.isFile())try{
            JSONObject hot=new JSONObject(read(new FileInputStream(hotMarker)));
            int baseCode=hot.optInt("baseApkVersionCode",-1);
            String hotSha=hot.optString("archiveSha256","");
            String hotBase=hot.optString("baseAssetSha256","");
            if(baseCode==com.oas.android.BuildConfig.VERSION_CODE && !hotSha.isEmpty() && hotBase.equals(digest) && marker.isFile() && read(new FileInputStream(marker)).trim().equals(hotSha)){
                installed=true;
            }
        }catch(Exception ignored){}
        if(!installed && marker.isFile())try(InputStream input=new FileInputStream(marker)){installed=read(input).trim().equals(digest);}
        if(!installed){
            if(hotMarker.isFile())hotMarker.delete();
            root.mkdirs();
            try(InputStream raw=context.getAssets().open("runtime/oas-runtime.zip");java.security.DigestInputStream checked=new java.security.DigestInputStream(raw,MessageDigest.getInstance("SHA-256"));ZipInputStream archive=new ZipInputStream(checked)){
                ZipEntry entry;String prefix=root.getCanonicalPath()+File.separator;
                while((entry=archive.getNextEntry())!=null){
                    String name=entry.getName();
                    if(name.startsWith("config/")||name.startsWith("log/"))continue;
                    File target=new File(root,name);if(!target.getCanonicalPath().startsWith(prefix))throw new SecurityException("Source archive path escaped app storage");
                    if(entry.isDirectory())target.mkdirs();else{
                        target.getParentFile().mkdirs();try(OutputStream output=new FileOutputStream(target)){byte[] bytes=new byte[16384];int n;while((n=archive.read(bytes))!=-1)output.write(bytes,0,n);}
                    }
                }
                // ZipInputStream may leave central-directory bytes unread; verify the complete asset separately.
            }
            MessageDigest hash=MessageDigest.getInstance("SHA-256");
            try(InputStream input=context.getAssets().open("runtime/oas-runtime.zip")){byte[] bytes=new byte[16384];int n;while((n=input.read(bytes))!=-1)hash.update(bytes,0,n);}
            StringBuilder actual=new StringBuilder();for(byte b:hash.digest())actual.append(String.format(java.util.Locale.ROOT,"%02x",b&255));
            if(!digest.contentEquals(actual))throw new SecurityException("Runtime source checksum mismatch");
            try(OutputStream output=new FileOutputStream(new File(root,"runtime-manifest.json"))){output.write(manifest.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));}
            try(OutputStream output=new FileOutputStream(marker)){output.write(digest.getBytes(java.nio.charset.StandardCharsets.US_ASCII));}
        }
        // Also runs when the source pack is already current: an APK upgrade can retire packages
        // (e.g. ppocronnx) without changing the archive hash.
        pruneStaleEntries(root,manifest);
        // runtime-source.json 在 zip 里、但不在 manifest.files 里，老版本解包时可能被清掉；
        // 只要当前跑的就是内置快照，就从 assets 补一份（热更过的包不补，避免张冠李戴）。
        File sourceFile=new File(root,"runtime-source.json");
        if(!sourceFile.isFile()){
            try(InputStream in=context.getAssets().open("runtime/source.json")){
                String text=read(in);
                JSONObject src=new JSONObject(text);
                String markerText=marker.isFile()?read(new FileInputStream(marker)).trim():"";
                if(src.optString("archiveSha256","").equals(markerText)){
                    try(OutputStream out=new FileOutputStream(sourceFile)){out.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));}
                }
            }catch(Exception ignored){ }
        }
        return root;
    }
    /**
     * Drops top-level entries the new snapshot no longer ships (e.g. the retired ppocronnx),
     * otherwise every upgrade would leave its dead weight behind in app storage.
     * User data (config/log/data/cache) and the install markers are never touched.
     */
    private static void pruneStaleEntries(File root,JSONObject manifest){
        java.util.Set<String> keep=new java.util.HashSet<>();
        JSONArray files=manifest.optJSONArray("files");
        if(files!=null)for(int i=0;i<files.length();i++){
            String path=files.optJSONObject(i)==null?"":files.optJSONObject(i).optString("path","");
            if(path.isEmpty())continue;
            int slash=path.indexOf('/');
            keep.add(slash<0?path:path.substring(0,slash));
        }
        java.util.Set<String> reserved=new java.util.HashSet<>(java.util.Arrays.asList(
            "config","log","data","cache","runtime-manifest.json","runtime-source.json",".source-sha256",".hot-update.json"));
        File[] children=root.listFiles();
        if(children==null)return;
        for(File child:children){
            String name=child.getName();
            if(reserved.contains(name)||keep.contains(name))continue;
            deleteTree(child);
        }
    }
    private static void deleteTree(File target){
        File[] children=target.listFiles();
        if(children!=null)for(File child:children)deleteTree(child);
        target.delete();
    }
    private static String read(InputStream input)throws IOException{ByteArrayOutputStream output=new ByteArrayOutputStream();byte[] bytes=new byte[16384];int n;while((n=input.read(bytes))!=-1)output.write(bytes,0,n);return output.toString("UTF-8");}
}
