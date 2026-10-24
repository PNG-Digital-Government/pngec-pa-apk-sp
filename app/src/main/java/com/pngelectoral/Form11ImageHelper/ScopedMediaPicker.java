package com.pngelectoral.Form11ImageHelper;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.widget.Toast;

import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;

import com.pngelectoral.R;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class ScopedMediaPicker {

    public interface OnMediaChooseListener {
        void onMediaChoose(List<String> pathList, int type);
    }

    public static final int REQ_CAPTURE = 1101;
    public static final int RES_IMAGE = 1102;
    public static final int IMAGE_CROP_REQUEST_CODE = 1234;
    public static final int MEDIA_TYPE_IMAGE = 1;

    private final Activity activity;
    private Uri imageUri;
    private String imgPath = "";
    public int mediaType = MEDIA_TYPE_IMAGE;
    public OnMediaChooseListener onMediaChoose;

    private final String[] permissions = new String[]{Manifest.permission.CAMERA};

    public ScopedMediaPicker(Activity activity) {
        this.activity = activity;
    }

    public void startMediaPicker(int type, OnMediaChooseListener listener) {
        this.mediaType = type;
        this.onMediaChoose = listener;
        if (isPermissionsAllowed(permissions)) {
            chooseImage();
        }
    }

    private void chooseImage() {
        if (activity == null) return;
        Intent takePhotoIntent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
        takePhotoIntent.putExtra(MediaStore.EXTRA_OUTPUT, setImageUri());
        activity.startActivityForResult(takePhotoIntent, RES_IMAGE);
    }

    private Uri setImageUri() {
        if (activity == null) return null;
        File folder = new File(String.valueOf(activity.getExternalFilesDir(Environment.DIRECTORY_DCIM)));
        if (!folder.exists()) {
            folder.mkdirs();
        }

        String appName = FileUtilsKt.getApplicationName(activity);
        File file = new File(folder, appName + "_" + System.currentTimeMillis() + ".png");

        if (file.exists()) {
            file.delete();
        }
        try {
            file.createNewFile();
        } catch (IOException e) {
            e.printStackTrace();
        }

        imageUri = FileProvider.getUriForFile(
                activity,
                activity.getApplicationContext().getPackageName() + activity.getString(R.string.file_provider_name),
                file
        );
        imgPath = file.getAbsolutePath();
        return imageUri;
    }

    private boolean isPermissionsAllowed(String[] permissions) {
        if (activity == null) return false;
        boolean isGranted = true;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            for (String permission : permissions) {
                isGranted = ContextCompat.checkSelfPermission(activity, permission) == PackageManager.PERMISSION_GRANTED;
                if (!isGranted) break;
            }
        }
        if (!isGranted) {
            requestRequiredPermissions(permissions);
        }
        return isGranted;
    }

    private void requestRequiredPermissions(String[] permissions) {
        if (activity == null) return;
        List<String> pendingPermissions = new ArrayList<>();
        for (String permission : permissions) {
            if (ContextCompat.checkSelfPermission(activity, permission) == PackageManager.PERMISSION_DENIED) {
                pendingPermissions.add(permission);
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !pendingPermissions.isEmpty()) {
            ActivityCompat.requestPermissions(activity, pendingPermissions.toArray(new String[0]), REQ_CAPTURE);
        }
    }

    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == RES_IMAGE) {
            if (resultCode == Activity.RESULT_OK) {
                handleImageRequest(data);
            }
        } else if (requestCode == IMAGE_CROP_REQUEST_CODE) {
            if (resultCode == Activity.RESULT_OK && data != null) {
                if (onMediaChoose != null) {
                    onMediaChoose.onMediaChoose(Collections.singletonList(""), MEDIA_TYPE_IMAGE);
                }
            }
        }
    }

    private void handleImageRequest(Intent data) {
        if (activity == null) return;
        String compressedPath;
        if (data != null && data.getData() != null) {
            Uri uri = data.getData();
            String queryImageUrl = uri.getPath() != null ? uri.getPath() : "";
            compressedPath = ScalingUtilsKt.getScaledImagePath(activity, 1024, 1024, queryImageUrl);
        } else {
            compressedPath = ScalingUtilsKt.getScaledImagePath(activity, 1024, 1024, imgPath);
        }

        if (onMediaChoose != null) {
            onMediaChoose.onMediaChoose(Collections.singletonList(compressedPath), MEDIA_TYPE_IMAGE);
        }
    }

    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == REQ_CAPTURE) {
            if (isAllPermissionsGranted(grantResults)) {
                chooseImage();
            } else {
                Toast.makeText(activity, "Permission not granted", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private boolean isAllPermissionsGranted(int[] grantResults) {
        for (int grantResult : grantResults) {
            if (grantResult != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
        }
        return true;
    }
}
