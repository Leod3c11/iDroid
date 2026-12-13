// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.camera;

import android.Manifest;
import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.*;
import android.media.Image;
import android.media.ImageReader;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.util.Size;
import android.view.*;
import android.widget.*;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.*;

/** Independent Camera2 app. No iDroid runtime, guest process, or camera socket. */
public final class CameraActivity extends Activity implements TextureView.SurfaceTextureListener {
    private TextureView view;
    private TextView flashLabel, modeLabel;
    private ImageButton shutter;
    private CameraDevice camera;
    private CameraCaptureSession session;
    private CaptureRequest.Builder previewRequest;
    private ImageReader stillReader;
    private HandlerThread thread;
    private Handler handler;
    private String cameraId;
    private Size previewSize, photoSize;
    private boolean front, flash;
    private Uri latest;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setFlags(1024, 1024);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        buildUi();
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.CAMERA}, 41);
        else startCameraThread();
    }

    private int dp(int n) { return (int)(n * getResources().getDisplayMetrics().density + .5f); }
    private TextView label(String s, int size) {
        TextView t = new TextView(this); t.setText(s); t.setTextSize(size);
        t.setTextColor(Color.WHITE); t.setGravity(Gravity.CENTER); return t;
    }
    private void buildUi() {
        FrameLayout root = new FrameLayout(this); root.setBackgroundColor(Color.BLACK);
        view = new TextureView(this); view.setSurfaceTextureListener(this);
        root.addView(view, new FrameLayout.LayoutParams(-1,-1));
        LinearLayout top = new LinearLayout(this); top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(18),dp(12),dp(18),dp(12)); top.setBackgroundColor(0x55000000);
        flashLabel = label("FLASH OFF",13);
        flashLabel.setOnClickListener(v->{flash=!flash;flashLabel.setText(flash?"FLASH ON":"FLASH OFF");repeat();});
        modeLabel = label("PHOTO",14);
        TextView more = label("⋯",24); more.setOnClickListener(v->new android.app.AlertDialog.Builder(this).setTitle("Camera").setMessage("Standalone Android Camera2 port. Captures are saved to DCIM/Camera.").setPositiveButton("OK",null).show());
        top.addView(flashLabel,new LinearLayout.LayoutParams(dp(92),dp(48)));
        top.addView(modeLabel,new LinearLayout.LayoutParams(0,dp(48),1));
        top.addView(more,new LinearLayout.LayoutParams(dp(44),dp(48)));
        root.addView(top,new FrameLayout.LayoutParams(-1,dp(68),Gravity.TOP));
        LinearLayout bottom = new LinearLayout(this); bottom.setGravity(Gravity.CENTER);
        bottom.setPadding(dp(24),dp(10),dp(24),dp(20)); bottom.setBackgroundColor(0x99000000);
        ImageButton gallery = new ImageButton(this); gallery.setImageResource(android.R.drawable.ic_menu_gallery);
        gallery.setBackgroundColor(Color.TRANSPARENT); gallery.setColorFilter(Color.WHITE);
        gallery.setOnClickListener(v->{Intent i=new Intent(Intent.ACTION_VIEW);i.setDataAndType(latest!=null?latest:MediaStore.Images.Media.EXTERNAL_CONTENT_URI,"image/*");try{startActivity(i);}catch(Exception ignored){}});
        shutter = new ImageButton(this); shutter.setImageResource(android.R.drawable.ic_menu_camera);
        android.graphics.drawable.GradientDrawable circle=new android.graphics.drawable.GradientDrawable();
        circle.setShape(1);circle.setColor(Color.WHITE);circle.setStroke(dp(5),0xffaaaaaa);shutter.setBackground(circle);
        shutter.setContentDescription("Take photo");shutter.setOnClickListener(v->capture());
        ImageButton flip = new ImageButton(this);flip.setImageResource(android.R.drawable.ic_menu_rotate);
        flip.setBackgroundColor(Color.TRANSPARENT);flip.setColorFilter(Color.WHITE);flip.setContentDescription("Switch camera");
        flip.setOnClickListener(v->{front=!front;closeCamera();openCamera();});
        bottom.addView(gallery,new LinearLayout.LayoutParams(dp(56),dp(56)));
        LinearLayout.LayoutParams sp=new LinearLayout.LayoutParams(dp(78),dp(78));sp.setMargins(dp(28),0,dp(28),0);bottom.addView(shutter,sp);
        bottom.addView(flip,new LinearLayout.LayoutParams(dp(56),dp(56)));
        root.addView(bottom,new FrameLayout.LayoutParams(-1,dp(110),Gravity.BOTTOM));setContentView(root);
    }

    private void startCameraThread(){if(thread!=null)return;thread=new HandlerThread("camera2");thread.start();handler=new Handler(thread.getLooper());if(view.isAvailable())openCamera();}
    @Override public void onRequestPermissionsResult(int r,String[] p,int[] g){super.onRequestPermissionsResult(r,p,g);if(r==41&&g.length>0&&g[0]==PackageManager.PERMISSION_GRANTED)startCameraThread();else modeLabel.setText("CAMERA PERMISSION REQUIRED");}
    @Override protected void onResume(){super.onResume();if(thread==null&&checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED)startCameraThread();}
    @Override protected void onPause(){closeCamera();super.onPause();}
    @Override protected void onDestroy(){closeCamera();if(thread!=null){thread.quitSafely();try{thread.join(700);}catch(InterruptedException e){Thread.currentThread().interrupt();}thread=null;}super.onDestroy();}
    @Override public void onSurfaceTextureAvailable(SurfaceTexture s,int w,int h){if(handler!=null)openCamera();}
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture s,int w,int h){}
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture s){closeCamera();return true;}
    @Override public void onSurfaceTextureUpdated(SurfaceTexture s){}

    private Size choose(Size[] sizes,int maxW,int maxH){if(sizes==null)return null;Size best=null;long area=0;for(Size s:sizes){long a=(long)s.getWidth()*s.getHeight();if(s.getWidth()<=maxW&&s.getHeight()<=maxH&&a>area){best=s;area=a;}}return best!=null?best:(sizes.length==0?null:sizes[0]);}
    private void openCamera(){
        if(camera!=null||handler==null||!view.isAvailable())return;
        try{
            CameraManager m=getSystemService(CameraManager.class);cameraId=null;
            for(String id:m.getCameraIdList()){CameraCharacteristics c=m.getCameraCharacteristics(id);Integer f=c.get(CameraCharacteristics.LENS_FACING);if(f!=null&&f==(front?CameraCharacteristics.LENS_FACING_FRONT:CameraCharacteristics.LENS_FACING_BACK)){android.hardware.camera2.params.StreamConfigurationMap map=c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);if(map==null)continue;previewSize=choose(map.getOutputSizes(SurfaceTexture.class),1920,1080);photoSize=choose(map.getOutputSizes(android.graphics.ImageFormat.JPEG),4096,4096);if(previewSize!=null&&photoSize!=null){cameraId=id;break;}}}
            if(cameraId==null){modeLabel.setText("NO CAMERA");return;}
            m.openCamera(cameraId,new CameraDevice.StateCallback(){
                public void onOpened(CameraDevice c){camera=c;createSession();}
                public void onDisconnected(CameraDevice c){c.close();if(camera==c)camera=null;}
                public void onError(CameraDevice c,int e){c.close();if(camera==c)camera=null;runOnUiThread(()->modeLabel.setText("CAMERA ERROR "+e));}
            },handler);
        }catch(Exception e){modeLabel.setText("CAMERA UNAVAILABLE");}
    }
    private void createSession(){
        try{
            SurfaceTexture t=view.getSurfaceTexture();if(t==null||camera==null)return;t.setDefaultBufferSize(previewSize.getWidth(),previewSize.getHeight());
            Surface surface=new Surface(t);stillReader=ImageReader.newInstance(photoSize.getWidth(),photoSize.getHeight(),android.graphics.ImageFormat.JPEG,2);
            stillReader.setOnImageAvailableListener(r->{Image image=r.acquireNextImage();if(image!=null){try{save(image);}finally{image.close();}}},handler);
            previewRequest=camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);previewRequest.addTarget(surface);
            camera.createCaptureSession(Arrays.asList(surface,stillReader.getSurface()),new CameraCaptureSession.StateCallback(){
                public void onConfigured(CameraCaptureSession s){if(camera==null){s.close();return;}session=s;repeat();runOnUiThread(()->modeLabel.setText("PHOTO"));}
                public void onConfigureFailed(CameraCaptureSession s){runOnUiThread(()->modeLabel.setText("PREVIEW ERROR"));}
            },handler);
        }catch(Exception e){runOnUiThread(()->modeLabel.setText("PREVIEW ERROR"));}
    }
    private void repeat(){if(session==null||previewRequest==null)return;try{CameraCharacteristics c=getSystemService(CameraManager.class).getCameraCharacteristics(cameraId);boolean has=Boolean.TRUE.equals(c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE));previewRequest.set(CaptureRequest.CONTROL_MODE,CameraMetadata.CONTROL_MODE_AUTO);previewRequest.set(CaptureRequest.CONTROL_AF_MODE,CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);previewRequest.set(CaptureRequest.CONTROL_AE_MODE,has&&flash?CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH:CaptureRequest.CONTROL_AE_MODE_ON);session.setRepeatingRequest(previewRequest.build(),null,handler);}catch(Exception ignored){}}
    private void capture(){if(camera==null||session==null)return;try{CaptureRequest.Builder b=camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);b.addTarget(stillReader.getSurface());b.set(CaptureRequest.CONTROL_MODE,CameraMetadata.CONTROL_MODE_AUTO);b.set(CaptureRequest.CONTROL_AF_MODE,CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);int rot=getWindowManager().getDefaultDisplay().getRotation();int deg=rot==Surface.ROTATION_90?90:rot==Surface.ROTATION_180?180:rot==Surface.ROTATION_270?270:0;int sensor=getSystemService(CameraManager.class).getCameraCharacteristics(cameraId).get(CameraCharacteristics.SENSOR_ORIENTATION);b.set(CaptureRequest.JPEG_ORIENTATION,(sensor+deg)%360);if(flash)b.set(CaptureRequest.CONTROL_AE_MODE,CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH);shutter.setEnabled(false);session.capture(b.build(),new CameraCaptureSession.CaptureCallback(){public void onCaptureCompleted(CameraCaptureSession s,CaptureRequest r,TotalCaptureResult x){runOnUiThread(()->shutter.setEnabled(true));}public void onCaptureFailed(CameraCaptureSession s,CaptureRequest r,CaptureFailure f){runOnUiThread(()->{shutter.setEnabled(true);modeLabel.setText("CAPTURE FAILED");});}},handler);}catch(Exception e){shutter.setEnabled(true);}}
    private void save(Image image){try{ByteBuffer b=image.getPlanes()[0].getBuffer();byte[] data=new byte[b.remaining()];b.get(data);String name=new SimpleDateFormat("yyyyMMdd_HHmmss",Locale.US).format(new Date());ContentValues v=new ContentValues();v.put(MediaStore.Images.Media.DISPLAY_NAME,"IMG_"+name+".jpg");v.put(MediaStore.Images.Media.MIME_TYPE,"image/jpeg");if(Build.VERSION.SDK_INT>=29)v.put(MediaStore.Images.Media.RELATIVE_PATH,"DCIM/Camera");Uri uri=getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,v);if(uri==null)throw new IllegalStateException();try(java.io.OutputStream out=getContentResolver().openOutputStream(uri)){out.write(data);}latest=uri;runOnUiThread(()->modeLabel.setText("SAVED"));}catch(Exception e){runOnUiThread(()->modeLabel.setText("SAVE FAILED"));}}
    private void closeCamera(){try{if(session!=null){session.close();session=null;}if(camera!=null){camera.close();camera=null;}if(stillReader!=null){stillReader.close();stillReader=null;}previewRequest=null;}catch(Exception ignored){}}
}
