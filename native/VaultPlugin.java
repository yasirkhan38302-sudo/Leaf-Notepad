package com.yasir.leafnotepad;

import android.app.Activity;
import android.content.ContentUris;
import android.content.Intent;
import android.content.IntentSender;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import androidx.activity.result.ActivityResult;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.IntentSenderRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.io.*;
import java.security.KeyStore;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

@CapacitorPlugin(name = "Vault")
public class VaultPlugin extends Plugin {

    private ActivityResultLauncher<IntentSenderRequest> delLauncher;
    private PluginCall pending;
    private int importedCount = 0;

    @Override
    public void load() {
        delLauncher = getActivity().registerForActivityResult(
            new ActivityResultContracts.StartIntentSenderForResult(),
            r -> {
                if (pending != null) {
                    JSObject o = new JSObject();
                    o.put("imported", importedCount);
                    o.put("originalsDeleted", r.getResultCode() == Activity.RESULT_OK);
                    pending.resolve(o);
                    pending = null;
                }
            });
    }

    // ---------- encryption (key lives inside Android Keystore) ----------
    private SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (!ks.containsAlias("leafvault")) {
            KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            g.init(new KeyGenParameterSpec.Builder("leafvault",
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build());
            return g.generateKey();
        }
        return (SecretKey) ks.getKey("leafvault", null);
    }

    private void enc(byte[] data, File f) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key());
        byte[] iv = c.getIV();
        try (FileOutputStream o = new FileOutputStream(f)) {
            o.write(iv.length);
            o.write(iv);
            o.write(c.doFinal(data));
        }
    }

    private byte[] dec(File f) throws Exception {
        byte[] all;
        try (FileInputStream in = new FileInputStream(f)) { all = readAll(in); }
        int n = all[0] & 0xff;
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, all, 1, n));
        return c.doFinal(all, 1 + n, all.length - 1 - n);
    }

    private byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int r;
        while ((r = in.read(buf)) > 0) b.write(buf, 0, r);
        return b.toByteArray();
    }

    private File dir() {
        File d = new File(getContext().getFilesDir(), "vault");
        d.mkdirs();
        return d;
    }

    // ---------- image helpers ----------
    private byte[] scaled(byte[] data, int max, int q) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, o);
        int s = 1;
        while (o.outWidth / s > max * 2 || o.outHeight / s > max * 2) s *= 2;
        o = new BitmapFactory.Options();
        o.inSampleSize = s;
        Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length, o);
        if (b == null) return null;
        float r = Math.min(1f, (float) max / Math.max(b.getWidth(), b.getHeight()));
        int deg = 0;
        try {
            int ori = new ExifInterface(new ByteArrayInputStream(data))
                    .getAttributeInt(ExifInterface.TAG_ORIENTATION, 1);
            deg = ori == 6 ? 90 : ori == 3 ? 180 : ori == 8 ? 270 : 0;
        } catch (Exception e) { }
        Matrix m = new Matrix();
        m.postScale(r, r);
        m.postRotate(deg);
        Bitmap t = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        t.compress(Bitmap.CompressFormat.JPEG, q, bo);
        return bo.toByteArray();
    }

    private Uri mediaUri(Uri u) {
        try {
            if ("com.android.providers.media.documents".equals(u.getAuthority())) {
                String[] p = DocumentsContract.getDocumentId(u).split(":");
                if (p[0].equals("image"))
                    return ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, Long.parseLong(p[1]));
            } else if (MediaStore.AUTHORITY.equals(u.getAuthority())) {
                return u;
            }
        } catch (Exception e) { }
        return null;
    }

    private void importOne(Uri u) throws Exception {
        byte[] data;
        try (InputStream in = getContext().getContentResolver().openInputStream(u)) { data = readAll(in); }
        byte[] th = scaled(data, 320, 80);
        if (th == null) throw new Exception("not an image");
        String id = UUID.randomUUID().toString();
        enc(th, new File(dir(), id + ".t"));
        enc(data, new File(dir(), id + ".d"));
    }

    // ---------- plugin methods ----------
    @PluginMethod
    public void pickImages(PluginCall call) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("image/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(call, i, "onPick");
    }

    @ActivityCallback
    private void onPick(PluginCall call, ActivityResult result) {
        if (call == null) return;
        Intent d = result.getData();
        if (result.getResultCode() != Activity.RESULT_OK || d == null) {
            JSObject o = new JSObject();
            o.put("imported", 0);
            call.resolve(o);
            return;
        }
        final List<Uri> uris = new ArrayList<>();
        if (d.getClipData() != null) {
            for (int k = 0; k < d.getClipData().getItemCount(); k++)
                uris.add(d.getClipData().getItemAt(k).getUri());
        } else if (d.getData() != null) {
            uris.add(d.getData());
        }
        call.setKeepAlive(true);
        new Thread(() -> {
            List<Uri> media = new ArrayList<>();
            int n = 0;
            for (Uri u : uris) {
                try {
                    importOne(u);
                    n++;
                    Uri m = mediaUri(u);
                    if (m != null) media.add(m);
                } catch (Throwable e) { }
            }
            final int cnt = n;
            getActivity().runOnUiThread(() -> {
                importedCount = cnt;
                if (Build.VERSION.SDK_INT >= 30 && !media.isEmpty() && cnt > 0) {
                    try {
                        IntentSender is = MediaStore.createDeleteRequest(
                                getContext().getContentResolver(), media).getIntentSender();
                        pending = call;
                        delLauncher.launch(new IntentSenderRequest.Builder(is).build());
                        return;
                    } catch (Exception e) { pending = null; }
                }
                JSObject o = new JSObject();
                o.put("imported", cnt);
                o.put("originalsDeleted", false);
                call.resolve(o);
            });
        }).start();
    }

    @PluginMethod
    public void list(PluginCall call) {
        File[] fs = dir().listFiles((dd, name) -> name.endsWith(".d"));
        JSArray a = new JSArray();
        if (fs != null) {
            Arrays.sort(fs, (x, y) -> Long.compare(y.lastModified(), x.lastModified()));
            for (File f : fs) a.put(f.getName().replace(".d", ""));
        }
        JSObject o = new JSObject();
        o.put("ids", a);
        call.resolve(o);
    }

    private void send(PluginCall call, String ext, int max) {
        try {
            String id = call.getString("id");
            if (id == null || !id.matches("[a-f0-9-]+")) { call.reject("bad id"); return; }
            byte[] d = dec(new File(dir(), id + ext));
            if (max > 0) d = scaled(d, max, 90);
            JSObject o = new JSObject();
            o.put("data", Base64.encodeToString(d, Base64.NO_WRAP));
            call.resolve(o);
        } catch (Throwable e) { call.reject("failed"); }
    }

    @PluginMethod public void thumb(PluginCall call) { send(call, ".t", 0); }
    @PluginMethod public void full(PluginCall call) { send(call, ".d", 2048); }

    @PluginMethod
    public void remove(PluginCall call) {
        String id = call.getString("id");
        if (id == null || !id.matches("[a-f0-9-]+")) { call.reject("bad id"); return; }
        new File(dir(), id + ".d").delete();
        new File(dir(), id + ".t").delete();
        call.resolve();
    }
}
