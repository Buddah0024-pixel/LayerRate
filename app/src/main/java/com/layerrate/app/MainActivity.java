package com.layerrate.app;

import android.app.*;
import android.os.*;
import android.content.*;
import android.graphics.Color;
import android.net.Uri;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import org.json.JSONObject;
import java.net.*;
import java.io.*;

public class MainActivity extends Activity {
  WebView web;
  private ValueCallback<Uri[]> photoCallback;
  private Uri cameraPhotoUri;
  private static final int PHOTO_REQUEST = 4242;
  @Override protected void onActivityResult(int requestCode,int resultCode,Intent data) {
    super.onActivityResult(requestCode,resultCode,data);
    if(requestCode == SCAN_CAMERA || requestCode == SCAN_GALLERY) {
      if(resultCode != RESULT_OK) {finishScanFile();scanBusy=false;return;}
      Uri selected = requestCode==SCAN_CAMERA && scanFile!=null
        ? androidx.core.content.FileProvider.getUriForFile(this,getPackageName()+".scanfiles",scanFile)
        : data!=null ? data.getData() : null;
      recognizeSlicerImage(selected);
      return;
    }
    if(requestCode != PHOTO_REQUEST || photoCallback == null) return;
    Uri[] results = null;
    if(resultCode == RESULT_OK) {
      if(data != null && data.getData() != null) results = new Uri[]{data.getData()};
      else if(cameraPhotoUri != null) results = new Uri[]{cameraPhotoUri};
    }
    photoCallback.onReceiveValue(results);
    photoCallback = null;
    cameraPhotoUri = null;
  }


  public static class ScanFileProvider extends androidx.core.content.FileProvider {}
  private static final int SCAN_CAMERA = 4243, SCAN_GALLERY = 4244;
  private File scanFile;
  private boolean scanBusy;
  private boolean pageReady;
  private JSONObject pendingScan;
  private void chooseSlicerScan() {
    if (scanBusy) return;
    new AlertDialog.Builder(this).setTitle("Scan slicer preview")
      .setMessage("Photograph the slicing results panel so the total grams and total print time are readable.")
      .setPositiveButton("Camera", (dialog, which) -> openSlicerCamera())
      .setNeutralButton("Gallery", (dialog, which) -> openSlicerGallery())
      .setNegativeButton("Cancel", null).show();
  }
  private void openSlicerCamera() {
    try {
      File dir = new File(getCacheDir(), "slicer-scans");
      if (!dir.exists() && !dir.mkdirs()) throw new IOException("Cannot create scan folder");
      // Remove abandoned temporary camera images from earlier sessions.
      File[] old = dir.listFiles();
      if (old != null) for (File f : old) if (f.lastModified() < System.currentTimeMillis()-86400000L) f.delete();
      scanFile = File.createTempFile("preview-", ".jpg", dir);
      Uri uri = androidx.core.content.FileProvider.getUriForFile(this, getPackageName()+".scanfiles", scanFile);
      Intent camera = new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE);
      camera.putExtra(android.provider.MediaStore.EXTRA_OUTPUT, uri);
      camera.setClipData(ClipData.newRawUri("Slicer preview", uri));
      camera.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
      scanBusy = true;
      startActivityForResult(camera, SCAN_CAMERA);
    } catch (Exception e) {
      finishScanFile();
      scanBusy = false;
      scanError("Camera could not be opened. Try Gallery instead.");
    }
  }
  private void openSlicerGallery() {
    try {
      Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
      pick.addCategory(Intent.CATEGORY_OPENABLE);
      pick.setType("image/*");
      scanBusy = true;
      startActivityForResult(pick, SCAN_GALLERY);
    } catch (Exception e) {
      scanBusy = false;
      scanError("No image picker is available.");
    }
  }
  private void finishScanFile() {
    if (scanFile != null) {
      try {
        Uri uri = androidx.core.content.FileProvider.getUriForFile(this, getPackageName()+".scanfiles", scanFile);
        revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
      } catch (Exception ignored) {}
      scanFile.delete();
      scanFile = null;
    }
  }
  private void scanError(String message) {
    if (!isFinishing() && !isDestroyed()) new AlertDialog.Builder(this)
      .setTitle("Scan slicer preview").setMessage(message).setPositiveButton("OK",null).show();
  }
  private void recognizeSlicerImage(Uri uri) {
    if (uri == null) {
      finishScanFile();
      scanBusy=false;
      scanError("No image was captured. Try again.");
      return;
    }
    scanBusy=true;
    final ProgressDialog progress = new ProgressDialog(this);
    progress.setMessage("Reading slicer preview…");
    progress.setCancelable(false);
    progress.show();
    new Thread(() -> {
      com.google.mlkit.vision.text.TextRecognizer reader = null;
      try {
        com.google.mlkit.vision.common.InputImage input;
        if (Build.VERSION.SDK_INT >= 28) {
          android.graphics.Bitmap bitmap = android.graphics.ImageDecoder.decodeBitmap(
            android.graphics.ImageDecoder.createSource(getContentResolver(), uri),
            (decoder, info, source) -> {
              decoder.setAllocator(android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE);
              int w=info.getSize().getWidth(), h=info.getSize().getHeight();
              float scale=Math.min(1f,4096f/Math.max(w,h));
              if(scale<1f) decoder.setTargetSize(Math.max(1,Math.round(w*scale)),Math.max(1,Math.round(h*scale)));
            });
          input = com.google.mlkit.vision.common.InputImage.fromBitmap(bitmap,0);
        } else {
          input = com.google.mlkit.vision.common.InputImage.fromFilePath(this,uri);
        }
        reader = com.google.mlkit.vision.text.TextRecognition.getClient(
          com.google.mlkit.vision.text.latin.TextRecognizerOptions.DEFAULT_OPTIONS);
        com.google.mlkit.vision.text.Text result = com.google.android.gms.tasks.Tasks.await(reader.process(input));
        JSONObject payload = new JSONObject();
        payload.put("text",result.getText());
        org.json.JSONArray elements = new org.json.JSONArray();
        for(com.google.mlkit.vision.text.Text.TextBlock block:result.getTextBlocks()) {
          for(com.google.mlkit.vision.text.Text.Line line:block.getLines()) {
            for(com.google.mlkit.vision.text.Text.Element el:line.getElements()) {
              android.graphics.Rect box=el.getBoundingBox();
              if(box==null) continue;
              JSONObject item=new JSONObject();
              item.put("t",el.getText()); item.put("x",box.left); item.put("y",box.top);
              item.put("r",box.right); item.put("b",box.bottom);
              elements.put(item);
            }
          }
        }
        payload.put("elements",elements);
        runOnUiThread(() -> {
          if (!isDestroyed()) progress.dismiss();
          finishScanFile(); scanBusy=false;
          if (isFinishing() || isDestroyed()) return;
          if (result.getText().trim().isEmpty()) scanError("No readable text found. Take a closer, sharper picture of the results panel.");
          else { pendingScan=payload; deliverScan(); }
        });
      } catch(Exception e) {
        runOnUiThread(() -> {
          if (!isDestroyed()) progress.dismiss();
          finishScanFile(); scanBusy=false;
          scanError("Could not read this image. Try a closer photo or screenshot.");
        });
      } finally {
        if(reader!=null) reader.close();
      }
    }).start();
  }
  private void deliverScan() {
    if (!pageReady || pendingScan==null || web==null) return;
    String safe = JSONObject.quote(pendingScan.toString());
    web.evaluateJavascript("window.reviewSlicerScan(JSON.parse("+safe+"))",null);
    pendingScan=null;
  }
  @Override protected void onSaveInstanceState(Bundle out) {
    super.onSaveInstanceState(out);
    if(scanFile!=null) out.putString("slicerScanFile",scanFile.getAbsolutePath());
    if(pendingScan!=null) out.putString("slicerScanResult",pendingScan.toString());
  }

  String pendingUrl;
  boolean updateAvailable = false;
  boolean initialResume = true;
  void showUpdateStatus(boolean available) {
    updateAvailable = available;
    if (web != null) {
      String label = available ? "Update Available" : "Check Update";
      String js = "(function(){var b=document.getElementById('check-update-button');if(!b)return;b.textContent='" + label + "';b.style.borderColor='" + (available ? "#16a34a" : "") + "';b.style.color='" + (available ? "#16a34a" : "") + "';})()";
      web.evaluateJavascript(js, null);
    }
  }
  @Override protected void onResume() {
    super.onResume();
    if (initialResume) { initialResume = false; return; }
    checkUpdates(false);
  }
  @Override public void onCreate(Bundle b) {
    super.onCreate(b);
    if(b!=null) {
      String path=b.getString("slicerScanFile");
      if(path!=null) scanFile=new File(path);
      String saved=b.getString("slicerScanResult");
      if(saved!=null) try {pendingScan=new JSONObject(saved);} catch(Exception ignored) {}
    }
    if (Build.VERSION.SDK_INT >= 35) {
    getWindow().setStatusBarContrastEnforced(false);
    getWindow().setNavigationBarContrastEnforced(false);
}

getWindow().getDecorView().setOnApplyWindowInsetsListener((view, insets) -> {
    android.graphics.Insets bars = insets.getInsets(
        WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars()
    );
    view.setPadding(0, bars.top, 0, bars.bottom);
    return insets;
});
    web = new WebView(this);
    web.getSettings().setJavaScriptEnabled(true);
    web.getSettings().setDomStorageEnabled(true);
    web.setWebChromeClient(new WebChromeClient() {
      @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
        if(photoCallback != null) photoCallback.onReceiveValue(null);
        photoCallback = callback;
        cameraPhotoUri = null;
        Intent gallery = new Intent(Intent.ACTION_GET_CONTENT);
        gallery.addCategory(Intent.CATEGORY_OPENABLE);
        gallery.setType("image/*");
        Intent chooser = Intent.createChooser(gallery,"Choose print photo");
        try {
          android.content.ContentValues values = new android.content.ContentValues();
          values.put(android.provider.MediaStore.Images.Media.DISPLAY_NAME,"LayerRate_"+System.currentTimeMillis()+".jpg");
          values.put(android.provider.MediaStore.Images.Media.MIME_TYPE,"image/jpeg");
          cameraPhotoUri = getContentResolver().insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values);
          if(cameraPhotoUri != null) {
            Intent camera = new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE);
            camera.putExtra(android.provider.MediaStore.EXTRA_OUTPUT,cameraPhotoUri);
            camera.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS,new Intent[]{camera});
          }
        } catch(Exception ignored) { cameraPhotoUri = null; }
        try { startActivityForResult(chooser,PHOTO_REQUEST); return true; }
        catch(Exception e) { photoCallback.onReceiveValue(null); photoCallback=null; return false; }
      }
    });
    web.setWebViewClient(new WebViewClient() {
      @Override public void onPageFinished(WebView view, String url) {
        showUpdateStatus(updateAvailable);
        pageReady=true;
        deliverScan();
      }
    });
    web.addJavascriptInterface(new Object() {
      @JavascriptInterface public void checkForUpdates() { runOnUiThread(() -> checkUpdates(true)); }
      @JavascriptInterface public void scanSlicerPreview() { runOnUiThread(() -> chooseSlicerScan()); }
    }, "LayerRateAndroid");
    web.loadUrl("file:///android_asset/index.html");
    setContentView(web);
    checkUpdates(false);
  }
  void checkUpdates(boolean manual) {
    if(BuildConfig.UPDATE_MANIFEST_URL.contains("REPLACE-WITH-YOUR-HOST")) {
      if(manual) new AlertDialog.Builder(this).setMessage("Update server not configured yet.").setPositiveButton("OK",null).show();
      return;
    }

    new Thread(() -> {
      try {
        URL url = new URL(BuildConfig.UPDATE_MANIFEST_URL + (BuildConfig.UPDATE_MANIFEST_URL.contains("?") ? "&" : "?") + "t=" + System.currentTimeMillis());
        if(!url.getProtocol().equals("https")) throw new Exception("HTTPS required");
        HttpURLConnection c = (HttpURLConnection)url.openConnection();
        c.setUseCaches(false);
        c.setRequestProperty("Cache-Control", "no-cache, no-store, max-age=0");
        c.setRequestProperty("Pragma", "no-cache");
        c.setConnectTimeout(10000); c.setReadTimeout(10000);
        if(c.getResponseCode()!=200) throw new Exception("Server error "+c.getResponseCode());
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        try(InputStream in=c.getInputStream()) {
          byte[] buf=new byte[4096]; int n;
          while((n=in.read(buf))!=-1) { out.write(buf,0,n); if(out.size()>65536) throw new Exception("Manifest too large"); }
        }
        JSONObject data=new JSONObject(out.toString("UTF-8"));
        int version=data.getInt("versionCode");
        String apk=data.getString("apkUrl");
        String notes=data.optString("notes","Bug fixes and improvements");
        if(!apk.startsWith("https://")) throw new Exception("APK must use HTTPS");
        runOnUiThread(() -> {

          showUpdateStatus(version > BuildConfig.VERSION_CODE);
          if(version>BuildConfig.VERSION_CODE && manual) {
            new AlertDialog.Builder(this).setTitle("LayerRate update available")
              .setMessage("Version "+data.optString("versionName","new")+"\n\n"+notes)
              .setNegativeButton("Later",null)
              .setPositiveButton("Download", (d,w)->download(apk)).show();
          } else if(manual) Toast.makeText(this,"LayerRate is up to date",Toast.LENGTH_LONG).show();
        });
      } catch(Exception e) {
        runOnUiThread(() -> {

          if(manual) new AlertDialog.Builder(this).setMessage("Unable to check for updates: "+e.getMessage()).setPositiveButton("OK",null).show();
        });
      }
    }).start();
  }
  void download(String apk) {
    try {
      DownloadManager.Request req=new DownloadManager.Request(Uri.parse(apk));
      req.setTitle("LayerRate update");
      req.setDescription("Tap download notification to install after download completes");
      req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
      req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS,"LayerRate-update.apk");
      ((DownloadManager)getSystemService(DOWNLOAD_SERVICE)).enqueue(req);
      new AlertDialog.Builder(this).setMessage("Downloading the update. When finished, tap the download notification and approve the Android installation.").setPositiveButton("OK",null).show();
    } catch(Exception e) { Toast.makeText(this,"Download failed: "+e.getMessage(),Toast.LENGTH_LONG).show(); }
  }
  @Override public void onBackPressed() {
    if(web.canGoBack()) web.goBack(); else super.onBackPressed();
  }
}
